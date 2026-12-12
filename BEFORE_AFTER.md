# DroidXScript change log for review

Baseline is upstream v0.6.0-beta (`0510434`). Each section describes observed behavior or a code path, the change, and a way to check it. Test results are recorded separately below.

## Local HTTP server

**Before.** Body accounting added two signed integers before checking the limit. The trailer reader had no combined budget and accepted an incomplete ending. The line reader discarded stray carriage returns.

**After.** Check remaining capacity before allocating each chunk. Require complete lines and chunk separators. Limit trailers to 32 KiB in total, including line endings. An oversized body returns 413 and malformed framing returns 400 before script dispatch.

**Check.** Run `LocalHttpServerManagerTest`. The loopback cases cover an exact fit, cumulative overflow, a large size declaration, excessive trailers, incomplete input and invalid delimiters.
