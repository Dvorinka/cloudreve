package cmd

// Error reporting to the self-hosted Rustrak instance (Sentry protocol).
// SENTRY_DSN unset keeps the SDK a no-op, so local runs need no config.

import (
	"fmt"
	"os"
	"time"

	"github.com/getsentry/sentry-go"
)

// initSentry installs the global Sentry hub and returns the flush function the
// process should defer. Errors only: Cloudreve has no tracing story to join.
func initSentry(env, release string) func() {
	dsn := os.Getenv("SENTRY_DSN")
	if dsn == "" {
		return func() {}
	}
	if env == "" {
		env = "production"
	}
	if err := sentry.Init(sentry.ClientOptions{
		Dsn:              dsn,
		Environment:      env,
		Release:          release,
		SendDefaultPII:   false,
		AttachStacktrace: true,
	}); err != nil {
		fmt.Fprintln(os.Stderr, "cloudreve: sentry init:", err)
		return func() {}
	}
	return func() { sentry.Flush(3 * time.Second) }
}
