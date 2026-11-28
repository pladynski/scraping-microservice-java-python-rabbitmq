# scraping-microservice-java-python-rabbitmq

A sample web scraping service demonstrating how to build a message driven application using RabbitMQ. The application consists of three parts: front-end developed in Knockout.js, that is communicating with a Spring Boot Java api, which in turn is offloading scraping tasks to a Python microservice.

![Architecture](http://www.bernhardwenzel.com/images/posts/scraper-microservice/scraper-microservice.jpg)

Original blog post: <http://bernhardwenzel.com/articles/how-to-build-a-message-driven-microservice-application/>

## Graftcode version

This fork keeps **RabbitMQ and the architecture of the original**, and shows how the same Java → Python hand-off looks with [Graftcode](https://www.graftcode.com): the Java API calls the Python scraper through a typed **graft**, and Graftcode's official [RabbitMQ plugin](https://github.com/grft-dev/graftcode-extensions/tree/main/communication-plugins/rabbitmq) carries each call over the broker.

Upstream, the Spring Boot API publishes a JSON `TaskMessage` to `tasks.queue`, the Python 2 `worker.py` (pika) consumes it, runs `Scraper().scrape(url)` and publishes the result to `scrapingresult.queue`, and a Spring AMQP listener hands it to `ScrapingResultHandler`, which stores the summary in PostgreSQL.

In this fork:

- **Python side:** instead of the hand-written pika consumer, Graftcode Gateway (`gg`) hosts the scraper's public method and its RabbitMQ plugin **consumes `tasks.queue`**. For every request it runs the unchanged `Scraper().scrape(url)` and publishes the result to the caller's reply queue (AMQP `reply-to` + `correlation-id`).
- **Java side:** instead of `rabbitTemplate.convertAndSend(...)` plus a listener, `TaskProducer` calls `ScraperService.scrape(url)` from the generated Maven graft `graft.pypi:python-scraping-service`. The graft's RabbitMQ plugin publishes the call to `tasks.queue` and waits for the reply on its own exclusive reply queue (`amq.gen-…`). The result goes to the existing `ScrapingResultHandler`.

Still there: RabbitMQ, `tasks.queue`, the Spring AMQP configuration classes (they still declare `tasks.queue` at startup, and the plugin needs the queue to exist), two separate processes in two languages, PostgreSQL, the REST API and the Knockout front-end. `POST /bookmarks` still returns `201` before the summary arrives. The only messaging difference: the result comes back on the plugin's reply queue, so nothing is published to `scrapingresult.queue` any more (its listener is left in place, idle, to keep the diff small).

### How the RabbitMQ plugin is configured

Both sides use the same broker, queue and credentials as the original (`localhost:5672`, `user` / `password`, `tasks.queue`).

Gateway (`python-scraping-service/graft-plugin.json`, passed with `gg ... --config ./graft-plugin.json`):

```json
{ "name": "RabbitmqPlugin", "host": "localhost", "port": 5672, "queue": "tasks.queue",
  "user": "user", "password": "password", "vhost": "/" }
```

Caller (`java-api-backend/graftcode-config.json`; the graft picks this file up automatically from the working directory):

```json
{ "configurations": { "graft.pypi.python_scraping_service": {
    "plugin": { "name": "RabbitmqPlugin", "host": "localhost", "port": 5672, "queue": "tasks.queue",
                "user": "user", "password": "password", "vhost": "/", "rpcTimeoutMs": 120000 } } } }
```

`rpcTimeoutMs` is how long the caller waits for the reply. With 120 s, a call made while the scraper is down waits in `tasks.queue` and completes once the scraper is back (run C below), close to how the original queue behaves.

On Linux, use `"name": "RabbitmqPlugin"` (not `libRabbitmqPlugin`): `gg` adds the `lib` prefix and `.so` itself. `gg` looks for `libRabbitmqPlugin.so` next to the config file; the Java process loads it with `dlopen`, so start Java with `LD_LIBRARY_PATH` pointing at the folder that holds it.

### What changed

| Side | File | Change |
| --- | --- | --- |
| Producer (`python-scraping-service`) | `graft/scraping_graft.py` (new) | Public `ScraperService.scrape(url: str) -> str`. It does what `worker.py`'s callback did (`url.strip()`, then the **unchanged** `Scraper().scrape(url)`) and returns the summary. |
| Producer | `graft-plugin.json`, `graft/pyproject.toml`, `run-graft-server.sh` (new) | RabbitMQ plugin config, module definition and start script: `gg --runtime python --modules ./graft/ --config ./graft-plugin.json`. |
| Producer | `scraper.py` | Python 3 syntax for 2 `print` lines and the `except` line. `gg` hosts CPython 3; gg 1.5.1 for Linux ships no Python 2.7 runtime library. |
| Consumer (`java-api-backend`) | `amqp/TaskProducer.java` | `sendNewTask()` keeps its name and call site (`BookmarkEventHandler`). It runs `ScraperService.scrape(url)` in the background (over RabbitMQ) and passes the result to the existing `ScrapingResultHandler.handleMessage(...)`. |
| Consumer | `graftcode-config.json` (new) | RabbitMQ plugin config for the graft (above). |
| Consumer | `build.gradle` | Adds `graft.pypi:python-scraping-service:1.0.0` (from `mavenLocal()`) and `jaxb-api` (the graft targets Java 11, which no longer bundles the JAXB that Hibernate 5.0 needs). `spring-boot-starter-amqp` stays. |
| Repo | `.gitignore` | Ignores Graftcode runtime files and the plugin binary. |

Not changed: `RabbitMqConfiguration`, `TaskProducerConfiguration`, `ScrapingResultConsumerConfiguration`, `ScrapingResultHandler`, `ScrapingResultMessage`, `TaskMessage`, the `domain` package, `application.properties`, `worker.py`, the front-end, `Vagrantfile` and the provisioning scripts.

### Measured diff (vs upstream `0383ec3`, `git diff --numstat`)

| Scope | Files | Added | Removed |
| --- | --- | --- | --- |
| Consumer `TaskProducer.java` (RabbitTemplate send → graft call) | 1 | 12 | 2 |
| Producer `graft/scraping_graft.py` (new) | 1 | 17 | 0 |
| Producer `scraper.py` (Python 3 syntax) | 1 | 4 | 4 |
| Code only (`.java` + `.py`) | 3 | 33 | 6 |
| Plugin configs (`graftcode-config.json`, `graft-plugin.json`) | 2 | 25 | 0 |
| `build.gradle`, `pyproject.toml`, `run-graft-server.sh`, `.gitignore` | 4 | 23 | 0 |
| Everything except this README section | 9 | 81 | 6 |
| Everything, incl. this README section | 10 | 196 | 7 |

### How to run it locally (tested with gg 1.5.1, RabbitMQ plugin from graftcode-extensions v1.2.0, RabbitMQ 4.0.5, CPython 3.12.16, Temurin JDK 11.0.33, Gradle 4.10.3, PostgreSQL 17)

```bash
# RabbitMQ on localhost:5672 with user "user" / "password" (as in the original vagrant provisioning).
# PostgreSQL: database scrapingservicedb, user root / root (as in application.properties).
# The old postgresql 9.1 JDBC driver needs an md5 password and an md5 line for that user in pg_hba.conf.

# 0) RabbitMQ plugin binary (Linux x86_64): https://github.com/grft-dev/graftcode-extensions/releases
curl -fsSL https://github.com/grft-dev/graftcode-extensions/releases/download/v1.2.0/rabbitmq-linux-x86_64.tar.gz | tar -xz
cp libRabbitmqPlugin.so python-scraping-service/ && cp libRabbitmqPlugin.so java-api-backend/

# 1) Python scraper hosted by Graftcode Gateway, consuming tasks.queue through the plugin
#    gg: https://github.com/grft-dev/graftcode-gateway/releases
pip install sumy lxml lxml_html_clean nltk numpy requests
python -c "import nltk; nltk.download('punkt_tab')"
./python-scraping-service/run-graft-server.sh
#    If gg cannot find libpython, set HYPERTUBE_PYTHON_RUNTIME_PATH=/path/to/libpython3.12.so and PYTHONPATH=<site-packages>.

# 2) Fetch the generated graft into ~/.m2. Use the repository URL that gg prints (also at http://localhost:8111/maven).
mvn dependency:get -Dartifact=graft.pypi:python-scraping-service:1.0.0 \
  -DremoteRepositories=graftcode::default::https://grft.dev/maven2/<GUID>__free

# 3) Java API (JDK 11+, Gradle 4.x). Run it from java-api-backend/ so it finds graftcode-config.json.
cd java-api-backend && gradle build -x test && LD_LIBRARY_PATH=$PWD java -jar build/libs/demo-0.0.1-SNAPSHOT.jar

curl -H 'Content-Type: application/json' -d '{"url": "http://example.com/some-article", "note": "test"}' localhost:8080/bookmarks
curl localhost:8080/bookmarks     # "summary" is filled in after the reply comes back over RabbitMQ
```

### Smoke test (run on 2026-11-28, 22:49:36–22:51:04 Atlantic/Canary time)

Real processes, RabbitMQ 4.0.5, PostgreSQL 17.12, and three test pages on :8765 (`article.html`, `second.html`, a missing `missing.html`).

| Run | Processes | Result |
| --- | --- | --- |
| A. Upstream `0383ec3` (JDK 8, Python 2.7 `worker.py`, RabbitMQ) | java pid 136363, `worker.py` pid 136459 | 3 × `POST /bookmarks` → 201; all three bookmarks got their summary (2 LexRank sentences per page; for the missing page `Could not scrape summary. Reason: 404 Client Error: ...`). |
| B. This fork | **gg pid 136811** (Python scraper + RabbitMQ plugin), **java pid 136912** | Same 3 requests → 201 and the **same three summaries, character for character**. `rabbitmqctl list_connections`: one AMQP connection from gg (pid 136811) and two from java (pid 136912: Spring AMQP and the graft's plugin). `list_consumers`: gg consumes `tasks.queue`, java consumes its exclusive reply queue `amq.gen-SDh397Kdfj-lErCmy2nqhA`. The gg log shows 3 responses published to that reply queue. Java opened **no** connection to gg's own WebSocket port (0 connections to :8101). |
| C. Scraper stopped | gg pid 136811 killed, then restarted as pid 138155 | `POST /bookmarks` → 201. While gg was down, `tasks.queue` held **1 message with 0 consumers** and the summary was `null`. Within 8 s after the restarted gg started consuming, the queue was back to 0 and the bookmark had the right summary. |
| D. Broker stopped (`rabbitmqctl stop_app`) | | `POST` → 201, summary stays `null`; the Java log shows `Plugin transport request failed: RabbitMQ: cannot connect to localhost:5672`. No silent fallback. |
| E. Broker started again, gg restarted | gg pid 138818, the **same** java pid 136912 | The next call worked again without restarting Java. |

**Behavioural differences:** the call is request/reply, so the result comes back on the caller's reply queue instead of `scrapingresult.queue`. A call that waits longer than `rpcTimeoutMs` fails on the caller side. Upstream's single worker scrapes one URL at a time; the fork sends calls in parallel from the JVM's common pool, so in run B the summaries arrived in a different order. The stored data was the same.

### Links

- Graftcode: https://www.graftcode.com
- Graftcode RabbitMQ plugin: https://github.com/grft-dev/graftcode-extensions/tree/main/communication-plugins/rabbitmq
- Plugin server config in Graftcode Gateway: https://github.com/grft-dev/graftcode-gateway#plugin-server-config
- Expose a Python backend: https://docs.graftcode.com/quick-start/expose-backend/python
- Graftcode Gateway v1.5.1: https://github.com/grft-dev/graftcode-gateway/releases/tag/v1.5.1
