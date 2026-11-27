"""Graftcode contract of python-scraping-service, hosted by Graftcode Gateway (gg) in its own process.

Does the same work as worker.py's RabbitMQ callback (url.strip() -> Scraper().scrape(url)), but the
summary goes back to the caller as the return value instead of being published to scrapingresult.queue
(the caller already knows the url it asked for).
"""
import os as _os
import sys as _sys

_sys.path.insert(0, _os.path.join(_os.path.dirname(_os.path.abspath(__file__)), ".."))
from scraper import Scraper as _Scraper  # noqa: E402  (existing python-scraping-service code)


class ScraperService:
    @staticmethod
    def scrape(url: str) -> str:
        return _Scraper().scrape(url.strip()).summary
