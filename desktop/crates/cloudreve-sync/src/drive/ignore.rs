//! Gitignore-style pattern matching for sync ignore rules.
//!
//! This module provides an `IgnoreMatcher` that can match file paths against
//! gitignore-style patterns. Patterns are relative to the sync root path,
//! and input paths are expected to be absolute paths.

use anyhow::{Context, Result};
use globset::Glob;
use std::path::{Path, PathBuf};

/// Filenames in the sync root that hold additional ignore patterns,
/// one gitignore-style pattern per line.
pub const IGNORE_FILE_NAMES: &[&str] = &[".cloudreveignore", ".ignore"];

/// Returns true if `filename` is an ignore-pattern filename.
pub fn is_ignore_file_name(filename: &str) -> bool {
    IGNORE_FILE_NAMES.contains(&filename)
}

/// Read ignore patterns from ignore files at the sync root.
/// Missing or unreadable files are skipped silently.
pub fn read_ignore_files(sync_root: &Path) -> Vec<String> {
    let mut patterns = Vec::new();
    for name in IGNORE_FILE_NAMES {
        if let Ok(content) = std::fs::read_to_string(sync_root.join(name)) {
            patterns.extend(content.lines().map(str::to_string));
        }
    }
    patterns
}

/// A single ordered ignore rule. Negated rules re-include paths matched by
/// earlier rules, following gitignore's last-match-wins semantics.
#[derive(Debug, Clone)]
struct IgnoreRule {
    negated: bool,
    matcher: globset::GlobMatcher,
}

/// A wrapper around compiled ignore rules (gitignore-style).
///
/// The matcher stores the sync root path and automatically strips it from
/// absolute paths before matching against the patterns.
#[derive(Debug, Clone)]
pub struct IgnoreMatcher {
    rules: Vec<IgnoreRule>,
    /// Original patterns for debugging/logging
    patterns: Vec<String>,
    /// The sync root path - patterns are relative to this path
    sync_root: PathBuf,
}

impl IgnoreMatcher {
    /// Build an IgnoreMatcher from a list of gitignore-style patterns.
    ///
    /// # Arguments
    /// * `patterns` - List of gitignore-style patterns
    /// * `sync_root` - The sync root path. All patterns are relative to this path,
    ///                 and input paths will have this prefix stripped before matching.
    ///
    /// # Pattern Syntax
    /// - `*.log` - Matches any file ending with `.log` anywhere in the tree
    /// - `temp/` - Ignores a directory and everything beneath it
    /// - `/build` - Matches `build` only at the sync root level
    /// - `docs/*.md` - Matches `.md` files in any `docs` directory
    /// - `!keep.log` - Re-includes a path matched by an earlier pattern
    /// - `#comment` - Lines starting with `#` are treated as comments
    pub fn new(patterns: &[String], sync_root: PathBuf) -> Result<Self> {
        let mut rules: Vec<IgnoreRule> = Vec::new();

        for pattern in patterns {
            let pattern = pattern.trim();
            if pattern.is_empty() || pattern.starts_with('#') {
                continue;
            }

            let (negated, raw) = match pattern.strip_prefix('!') {
                Some(rest) => (true, rest.trim()),
                None => (false, pattern),
            };
            if raw.is_empty() {
                continue;
            }

            let directory_only = raw.ends_with('/') || raw.ends_with('\\');
            let raw = raw.trim_end_matches(['/', '\\']);
            if raw.is_empty() {
                continue;
            }

            let normalized = raw.replace('\\', "/");
            let anchored = normalized.starts_with('/');
            let normalized = normalized.trim_start_matches('/');
            let has_separator = normalized.contains('/');

            let base_globs: Vec<String> = if anchored || has_separator && anchored {
                vec![normalized.to_string()]
            } else if has_separator {
                // Existing semantics: a pattern containing a separator matches
                // at any depth (for example `docs/*.md` under `project/`).
                vec![format!("**/{}", normalized)]
            } else {
                vec![format!("**/{}", normalized)]
            };

            // A directory pattern must match both the directory entry itself
            // and every descendant, including when the directory is empty.
            let mut glob_patterns = Vec::new();
            for base in base_globs {
                if directory_only {
                    glob_patterns.push(format!("{}/**", base));
                }
                glob_patterns.push(base);
            }

            for glob_pattern in glob_patterns {
                let glob = Glob::new(&glob_pattern)
                    .with_context(|| format!("Invalid ignore pattern: {}", pattern))?;
                rules.push(IgnoreRule {
                    negated,
                    matcher: glob.compile_matcher(),
                });
            }
        }

        // Default office temp/lock files are always ignored.
        for default_pattern in ["**/~*", "**/.~lock.*", "**/~*.tmp"] {
            let glob = Glob::new(default_pattern)?;
            rules.push(IgnoreRule {
                negated: false,
                matcher: glob.compile_matcher(),
            });
        }

        Ok(Self {
            rules,
            patterns: patterns.to_vec(),
            sync_root,
        })
    }

    /// Create an empty matcher that matches nothing.
    pub fn empty(sync_root: PathBuf) -> Self {
        Self {
            rules: Vec::new(),
            patterns: Vec::new(),
            sync_root,
        }
    }

    fn matches_normalized(&self, normalized: &str) -> bool {
        let mut ignored = false;
        for rule in &self.rules {
            if rule.matcher.is_match(normalized) {
                ignored = !rule.negated;
            }
        }
        ignored
    }

    /// Check if an absolute path matches any of the ignore patterns.
    ///
    /// The path will have the sync root prefix stripped before matching.
    /// If the path is not under the sync root, it will not match any patterns.
    ///
    /// # Arguments
    /// * `path` - The absolute path to check
    ///
    /// # Returns
    /// `true` if the path matches any ignore pattern, `false` otherwise
    pub fn is_match<P: AsRef<Path>>(&self, path: P) -> bool {
        let path = path.as_ref();

        // Try to get the relative path from sync root
        let relative_path = match path.strip_prefix(&self.sync_root) {
            Ok(rel) => rel,
            Err(_) => {
                // Path is not under sync root, cannot match
                return false;
            }
        };

        // Convert to forward slashes for consistent matching across platforms
        let normalized = relative_path.to_string_lossy().replace('\\', "/");

        self.matches_normalized(&normalized)
    }

    /// Check if a path (given as relative path from sync root) matches any patterns.
    ///
    /// Use this when you already have a relative path.
    ///
    /// # Arguments
    /// * `relative_path` - Path relative to sync root
    ///
    /// # Returns
    /// `true` if the path matches any ignore pattern, `false` otherwise
    pub fn is_match_relative<P: AsRef<Path>>(&self, relative_path: P) -> bool {
        let normalized = relative_path.as_ref().to_string_lossy().replace('\\', "/");

        self.matches_normalized(&normalized)
    }

    /// Check if a filename (without path) matches any of the ignore patterns.
    ///
    /// This is useful for quick checks on just the filename.
    /// Note: This only matches patterns that don't contain path separators.
    ///
    /// # Arguments
    /// * `filename` - The filename to check (without path)
    ///
    /// # Returns
    /// `true` if the filename matches any ignore pattern, `false` otherwise
    pub fn is_match_filename(&self, filename: &str) -> bool {
        self.matches_normalized(filename)
    }

    /// Get the original patterns for debugging/logging.
    pub fn patterns(&self) -> &[String] {
        &self.patterns
    }

    /// Get the sync root path.
    pub fn sync_root(&self) -> &Path {
        &self.sync_root
    }

    /// Check if the matcher has any patterns.
    pub fn is_empty(&self) -> bool {
        self.rules.is_empty()
    }

    /// Get the number of compiled rules.
    pub fn len(&self) -> usize {
        self.rules.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_sync_root() -> PathBuf {
        if cfg!(windows) {
            PathBuf::from(r"C:\Users\test\sync")
        } else {
            PathBuf::from("/Users/test/sync")
        }
    }

    fn test_path(rel: &str) -> PathBuf {
        test_sync_root().join(rel.replace('/', std::path::MAIN_SEPARATOR_STR))
    }

    fn outside_sync_root_path() -> PathBuf {
        if cfg!(windows) {
            PathBuf::from(r"C:\Other\path\debug.log")
        } else {
            PathBuf::from("/Other/path/debug.log")
        }
    }

    #[test]
    fn test_simple_pattern() {
        let sync_root = test_sync_root();
        let patterns = vec!["*.log".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        assert!(matcher.is_match(test_path("debug.log")));
        assert!(matcher.is_match(test_path("subdir/error.log")));
        assert!(!matcher.is_match(test_path("readme.txt")));
    }

    #[test]
    fn test_anchored_pattern() {
        let sync_root = test_sync_root();
        let patterns = vec!["/build".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        assert!(matcher.is_match(test_path("build")));
        assert!(!matcher.is_match(test_path("src/build")));
    }

    #[test]
    fn test_directory_pattern() {
        let sync_root = test_sync_root();
        let patterns = vec!["node_modules".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        assert!(matcher.is_match(test_path("node_modules")));
        assert!(matcher.is_match(test_path("project/node_modules")));
    }

    #[test]
    fn test_directory_trailing_slash_ignores_subtree() {
        let sync_root = test_sync_root();
        let patterns = vec!["assets/cache/".to_string(), "/root-tmp/".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root).unwrap();

        assert!(matcher.is_match(test_path("assets/cache")));
        assert!(matcher.is_match(test_path("assets/cache/a/b/file.bin")));
        assert!(matcher.is_match(test_path("root-tmp/file")));
        assert!(!matcher.is_match(test_path("nested/root-tmp/file")));
        assert!(!matcher.is_match(test_path("assets/other/file.bin")));
    }

    #[test]
    fn test_negated_pattern_reincludes_earlier_match() {
        let sync_root = test_sync_root();
        let patterns = vec![
            "*.log".to_string(),
            "!keep.log".to_string(),
            "drafts/".to_string(),
            "!drafts/final.md".to_string(),
        ];
        let matcher = IgnoreMatcher::new(&patterns, sync_root).unwrap();

        assert!(matcher.is_match(test_path("debug.log")));
        assert!(matcher.is_match(test_path("logs/trace.log")));
        assert!(!matcher.is_match(test_path("keep.log")));
        assert!(!matcher.is_match(test_path("logs/keep.log")));
        assert!(matcher.is_match(test_path("drafts/notes.md")));
        assert!(!matcher.is_match(test_path("drafts/final.md")));
    }

    #[test]
    fn test_path_pattern() {
        let sync_root = test_sync_root();
        let patterns = vec!["docs/*.md".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        assert!(matcher.is_match(test_path("docs/readme.md")));
        assert!(matcher.is_match(test_path("project/docs/api.md")));
        assert!(!matcher.is_match(test_path("readme.md")));
    }

    #[test]
    fn test_comment_and_empty_lines() {
        let sync_root = test_sync_root();
        let patterns = vec![
            "# This is a comment".to_string(),
            "".to_string(),
            "  ".to_string(),
            "*.tmp".to_string(),
        ];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        assert_eq!(matcher.len(), 4); // 1 user pattern + 3 default office temp patterns
        assert!(matcher.is_match(test_path("file.tmp")));
        assert!(!matcher.is_match(test_path("file.txt")));
    }

    #[test]
    fn test_path_outside_sync_root() {
        let sync_root = test_sync_root();
        let patterns = vec!["*.log".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root.clone()).unwrap();

        // Path outside sync root should never match
        assert!(!matcher.is_match(outside_sync_root_path()));
    }

    #[test]
    fn test_read_ignore_files() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();

        // No files -> no patterns
        assert!(read_ignore_files(root).is_empty());

        std::fs::write(root.join(".cloudreveignore"), "*.log\n# comment\nbuild/\n").unwrap();
        std::fs::write(root.join(".ignore"), "secret.txt\n").unwrap();
        let patterns = read_ignore_files(root);
        assert_eq!(patterns, vec!["*.log", "# comment", "build/", "secret.txt"]);

        // Patterns feed into a working matcher
        let matcher = IgnoreMatcher::new(&patterns, root.to_path_buf()).unwrap();
        assert!(matcher.is_match(root.join("debug.log")));
        assert!(matcher.is_match(root.join("secret.txt")));
        assert!(!matcher.is_match(root.join("readme.md")));
    }

    #[test]
    fn test_relative_path_matching() {
        let sync_root = test_sync_root();
        let patterns = vec!["*.log".to_string(), "/build".to_string()];
        let matcher = IgnoreMatcher::new(&patterns, sync_root).unwrap();

        assert!(matcher.is_match_relative("debug.log"));
        assert!(matcher.is_match_relative("subdir/error.log"));
        assert!(matcher.is_match_relative("build"));
        assert!(!matcher.is_match_relative("src/build"));
    }
}
