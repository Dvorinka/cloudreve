use std::{
    thread,
    time::{Duration, Instant},
};
use tokio::sync::oneshot;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RecvTimeoutError {
    Closed,
    Timeout,
}

/// Receive from a oneshot on a synchronous shell/OS callback thread without
/// allowing a stalled async worker to block that thread forever.
pub fn recv_oneshot_timeout<T>(
    mut rx: oneshot::Receiver<T>,
    timeout: Duration,
) -> Result<T, RecvTimeoutError> {
    let deadline = Instant::now() + timeout;
    loop {
        match rx.try_recv() {
            Ok(value) => return Ok(value),
            Err(oneshot::error::TryRecvError::Closed) => return Err(RecvTimeoutError::Closed),
            Err(oneshot::error::TryRecvError::Empty) => {}
        }

        let now = Instant::now();
        if now >= deadline {
            return Err(RecvTimeoutError::Timeout);
        }
        thread::sleep((deadline - now).min(Duration::from_millis(10)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receives_ready_value() {
        let (tx, rx) = oneshot::channel();
        tx.send(7).unwrap();
        assert_eq!(
            recv_oneshot_timeout(rx, Duration::from_millis(100)).unwrap(),
            7
        );
    }

    #[test]
    fn receives_delayed_value() {
        let (tx, rx) = oneshot::channel();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(15));
            let _ = tx.send(9);
        });
        assert_eq!(
            recv_oneshot_timeout(rx, Duration::from_millis(200)).unwrap(),
            9
        );
    }

    #[test]
    fn times_out_when_no_response_arrives() {
        let (_tx, rx) = oneshot::channel::<u8>();
        assert_eq!(
            recv_oneshot_timeout(rx, Duration::from_millis(10)),
            Err(RecvTimeoutError::Timeout)
        );
    }

    #[test]
    fn reports_closed_channel() {
        let (tx, rx) = oneshot::channel::<u8>();
        drop(tx);
        assert_eq!(
            recv_oneshot_timeout(rx, Duration::from_millis(100)),
            Err(RecvTimeoutError::Closed)
        );
    }
}
