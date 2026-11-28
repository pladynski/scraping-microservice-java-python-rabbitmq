package scraper.api.amqp;

import graft.pypi.scraping_graft.ScraperService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class TaskProducer
{
    @Autowired
    private ScrapingResultHandler scrapingResultHandler;

    // Graftcode: the graft call is published to tasks.queue by the RabbitMQ plugin (graftcode-config.json)
    // and the result comes back on the plugin's reply queue, instead of a separate scrapingresult.queue message.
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
