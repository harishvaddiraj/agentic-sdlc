# Load test

32 clients follow 50 short links as fast as they can. The test runs with the link cache on and off, and fails if any
request errors or any click goes uncounted. It never fails on speed.

```bash
(cd url-shortener && ./gradlew bootJar)
java loadtest/LoadTest.java url-shortener/build/libs/url-shortener.jar
```

Set `SHORTENER_DB_URL`, `SHORTENER_DB_USER` and `SHORTENER_DB_PASSWORD` to use PostgreSQL.

## One laptop run (8 cores, client and server together)

| Database | Cache | Redirects/s | p50 ms | p95 ms | p99 ms | Errors | Clicks counted |
|---|---|---|---|---|---|---|---|
| h2 | on | 4966 | 4.8 | 15.9 | 24.4 | 0 | 49405 of 49405 |
| h2 | off | 5414 | 4.5 | 14.4 | 22.3 | 0 | 53117 of 53117 |
| h2 | off | 5573 | 4.3 | 14.4 | 22.7 | 0 | 54833 of 54833 |
| h2 | on | 6980 | 3.3 | 12.8 | 18.6 | 0 | 68482 of 68482 |
| postgresql 19 | on | 3328 | 8.6 | 17.3 | 23.6 | 0 | 33889 of 33889 |
| postgresql 19 | off | 2594 | 10.5 | 25.7 | 39.8 | 0 | 27351 of 27351 |
| postgresql 19 | off | 3413 | 7.6 | 20.9 | 34.9 | 0 | 35379 of 35379 |
| postgresql 19 | on | 3910 | 6.9 | 16.0 | 28.2 | 0 | 39788 of 39788 |

- **Correctness holds.** Every redirect was counted, on both databases.
- **The cache helps less than its name suggests.** On in-process H2 there is no clear gain. On PostgreSQL, p95 was lower in
  both cached runs, but throughput varied too much between runs to claim a figure.
- **The click write is the next thing to improve.** Every redirect still waits for it. Batching clicks would be faster, but
  a crash could then lose some.
