# scraping-microservice-java-python-rabbitmq

A sample web scraping service demonstrating how to build a message driven application using RabbitMQ. The application consists of three parts: front-end developed in Knockout.js, that is communicating with a Spring Boot Java api, which in turn is offloading scraping tasks to a Python microservice.

![Architecture](http://www.bernhardwenzel.com/images/posts/scraper-microservice/scraper-microservice.jpg)

Original blog post: <http://bernhardwenzel.com/articles/how-to-build-a-message-driven-microservice-application/>

## Graftcode version

This fork replaces the **RabbitMQ round trip between the Java API and the Python scraper** with [Graftcode](https://www.graftcode.com).
Upstream, the Spring Boot API publishes a `TaskMessage` to `tasks.queue`, the Python 2 `worker.py` consumes it, runs `Scraper().scrape(url)` and publishes the result to `scrapingresult.queue`, and a Spring AMQP listener hands it to `ScrapingResultHandler`, which stores the summary in PostgreSQL.
In this fork the API calls the Python scraper directly through a **graft**: the Maven package `graft.pypi:python-scraping-service`, which Graftcode Gateway (`gg`) generated from the scraper's public method.

The topology is unchanged. The Java API (port 8080, PostgreSQL) and the Python scraper are still two separate processes in two languages. The scraper now runs inside `gg` on `ws://localhost:8101/ws`.
`ScrapingResultHandler`, the `Bookmark` entity, the repository, the event handler, the REST API and the Knockout front-end are unchanged. The call still runs in the background, so `POST /bookmarks` still returns `201` before the summary arrives.

### What changed

| Side | File | Change |
| --- | --- | --- |
| Producer (`python-scraping-service`) | `graft/scraping_graft.py` (new) | Public `ScraperService.scrape(url: str) -> str`. It does what `worker.py`'s callback did (`url.strip()`, then the **unchanged** `Scraper().scrape(url)`) and returns the summary instead of publishing it. |
| Producer | `graft/pyproject.toml`, `run-graft-server.sh` (new) | Module definition for `gg` and a start script: `gg --runtime python --modules ./graft/ --port 8101 --httpPort 8111`. |
| Producer | `scraper.py` | Python 3 syntax for 2 `print` lines and the `except` line. `gg` hosts CPython 3, and gg 1.5.1 for Linux ships no Python 2.7 runtime library. We checked that the edited file still runs on Python 2.7 and gives the same summary, so `worker.py` can still import it. |
| Consumer (`java-api-backend`) | `amqp/TaskProducer.java` | `sendNewTask()` keeps its name and call site (`BookmarkEventHandler`). It now runs `ScraperService.scrape(url)` in the background and passes the result to the existing `ScrapingResultHandler.handleMessage(...)`. Before, it ran `rabbitTemplate.convertAndSend("tasks.queue", ...)`. The host comes from `scraper.graft.host` in `application.properties` (`GraftConfig.host`). |
| Consumer | `RabbitMqConfiguration`, `TaskProducerConfiguration`, `ScrapingResultConsumerConfiguration` (deleted) | Connection factory, templates, queues and the listener container. They are no longer used. |
| Consumer | `build.gradle` | `spring-boot-starter-amqp` is replaced by `graft.pypi:python-scraping-service:1.0.0`, resolved from `mavenLocal()`. `jaxb-api` is added because the graft targets Java 11, and Java 11 no longer bundles JAXB, which Hibernate 5.0 needs. |
| Repo | `.gitignore` | Ignores the `gg` runtime cache `.graftcode/`. |

Not changed: `worker.py`, `requirements.txt`, `ScrapingResultHandler`, `ScrapingResultMessage`, `TaskMessage`, the whole `domain` package, `ScraperApiApplication`, `CORSFilter`, the front-end, `Vagrantfile` and the provisioning scripts.

### Measured diff (vs upstream `0383ec3`, `git diff --numstat`)

| Scope | Files | Added | Removed |
| --- | --- | --- | --- |
| Consumer `TaskProducer.java` (RabbitTemplate send → graft call) | 1 | 18 | 2 |
| Consumer AMQP config classes (deleted) | 3 | 0 | 127 |
| Producer `graft/scraping_graft.py` (new) | 1 | 17 | 0 |
| Producer `scraper.py` (Python 3 syntax) | 1 | 4 | 4 |
| Code only (`.java` + `.py`) | 6 | 39 | 133 |
| `build.gradle`, `application.properties`, `pyproject.toml`, `run-graft-server.sh`, `.gitignore` | 5 | 21 | 2 |
| Everything except this README section | 11 | 60 | 135 |
| Everything, incl. this README section | 12 | 148 | 136 |

Net, the Java side lost 111 lines of messaging glue (129 removed, 18 added) and gained no new configuration classes. The 1 removed README line is the last upstream line, re-added with a trailing newline.

### How to run it locally (tested with gg 1.5.1, CPython 3.12.16, Temurin JDK 11.0.33, Gradle 4.10.3, PostgreSQL 17, sumy 0.14.0, nltk 3.10.4, lxml 6.1.3; RabbitMQ not used)

```bash
# PostgreSQL: database scrapingservicedb, user root / root (as in application.properties).
# The old postgresql 9.1 JDBC driver needs an md5 password: SET password_encryption='md5'; ALTER ROLE root PASSWORD 'root';
# and an md5 line for that user in pg_hba.conf.

# 1) Python scraper hosted by Graftcode Gateway in its own process (ws://localhost:8101/ws)
#    gg: curl -fsSL grft.dev/get/gg | sh   (releases: https://github.com/grft-dev/graftcode-gateway/releases)
pip install sumy lxml lxml_html_clean nltk numpy requests
python -c "import nltk; nltk.download('punkt_tab')"
./python-scraping-service/run-graft-server.sh
#    If gg cannot find libpython, set HYPERTUBE_PYTHON_RUNTIME_PATH=/path/to/libpython3.12.so
#    and PYTHONPATH=<your site-packages>.

# 2) Fetch the generated graft into ~/.m2. Use the repository URL that gg prints (also at http://localhost:8111/maven).
#    Gradle 4.10.3 could not download from that feed in our test, so Maven fetches it and build.gradle reads it with mavenLocal().
mvn dependency:get -Dartifact=graft.pypi:python-scraping-service:1.0.0 \
  -DremoteRepositories=graftcode::default::https://grft.dev/maven2/<GUID>__free
#    (Without --projectKey the <GUID> changes on every gg restart. A fetched graft keeps working
#    as long as the public method stays the same.)

# 3) Java API (JDK 11+, Gradle 4.x because build.gradle uses `compile`)
cd java-api-backend && gradle build -x test && java -jar build/libs/demo-0.0.1-SNAPSHOT.jar

curl -H 'Content-Type: application/json' -d '{"url": "http://example.com/some-article", "note": "test"}' localhost:8080/bookmarks
curl localhost:8080/bookmarks     # "summary" is filled in after the scraper returns
```

### Smoke test (run on 2026-11-27, 09:54:28–09:55:22 Atlantic/Canary time)

Both runs used real processes, PostgreSQL 17.12 (pid 54461) and three test pages served on :8765 by `python3 -m http.server` (pid 96470): `article.html`, `second.html` and a missing `missing.html`.

| Run | Processes | Result |
| --- | --- | --- |
| A. Upstream `0383ec3` (JDK 8, Python 2.7, RabbitMQ) | java-api-backend pid 118242 on :8080, `worker.py` pid 118329, RabbitMQ (beam pid 23543) | 3 × `POST /bookmarks` → 201. All three bookmarks got a summary: the 2 LexRank sentences of each page, and for the missing page `Could not scrape summary. Reason: 404 Client Error: File not found for url: http://localhost:8765/missing.html`. |
| B. This fork (JDK 11, CPython 3.12 in gg) | python-scraping-service **gg pid 118561** on :8101, java-api-backend **pid 118632** on :8080 | Same 3 requests → 201, and the **same three summaries, character for character**. The only TCP client of gg :8101 was pid 118632. RabbitMQ had 0 connections before and after the requests. The fork's boot jar has 0 AMQP/Rabbit libraries. |
| C. This fork, gg stopped | gg pid 118561 killed | `POST /bookmarks` → 201 (the call is in the background), but the summary stays `null`. The Java log shows `Hypertube failed invoking INVOKE_STATIC_METHOD on the Python runtime exception=RuntimeException: WebSocket connection to ws://localhost:8101/ws failed.` There is no silent fallback. |

**Behavioural differences:** upstream queues a task while the worker is down, and the worker picks it up later. In this fork, a call made while the scraper is down fails, as run C shows, and nothing retries it. Upstream's single worker scrapes one URL at a time. The fork scrapes in parallel on the JVM's common pool, so in run B the summaries arrived in a different order. The stored data was the same.

### Links

- Graftcode: https://www.graftcode.com
- Graftcode vs. messaging, queues and events: https://www.graftcode.com/compare/queues
- Expose a Python backend: https://docs.graftcode.com/quick-start/expose-backend/python
- Connect microservices (Java): https://docs.graftcode.com/quick-start/connect-microservices/java
- Graftcode Gateway v1.5.1: https://github.com/grft-dev/graftcode-gateway/releases/tag/v1.5.1
