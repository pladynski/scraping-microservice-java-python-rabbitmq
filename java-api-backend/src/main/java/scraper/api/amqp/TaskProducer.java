package scraper.api.amqp;

import graft.pypi.python_scraping_service.GraftConfig;
import graft.pypi.scraping_graft.ScraperService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class TaskProducer
{
    @Autowired
    private ScrapingResultHandler scrapingResultHandler;

    @Value("${scraper.graft.host}")
    public void setScraperGraftHost(String host)
    {
        GraftConfig.host = host;
    }

    public void sendNewTask(TaskMessage taskMessage)
    {
        CompletableFuture.runAsync(() -> {
            final ScrapingResultMessage scrapingResult = new ScrapingResultMessage();
            scrapingResult.setUrl(taskMessage.getUrl());
            scrapingResult.setSummary(ScraperService.scrape(taskMessage.getUrl()));
            scrapingResultHandler.handleMessage(scrapingResult);
        });
    }

}
