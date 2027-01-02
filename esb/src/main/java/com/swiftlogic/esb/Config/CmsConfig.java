package com.swiftlogic.esb.Config;

import com.swiftlogic.esb.Adaptor.ServiceTokenProvider;
import com.swiftlogic.esb.cms.ObjectFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.oxm.jaxb.Jaxb2Marshaller;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.transport.http.HttpUrlConnectionMessageSender;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;

@Configuration
public class CmsConfig {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Bean
    public Jaxb2Marshaller cmsMarshaller() {
        Jaxb2Marshaller marshaller = new Jaxb2Marshaller();
        marshaller.setContextPath(ObjectFactory.class.getPackageName());
        return marshaller;
    }

    @Bean
    public WebServiceTemplate cmsTemplate(Jaxb2Marshaller cmsMarshaller, ServiceTokenProvider tokens,
                                          @Value("${adaptors.cms.url}") String url) {
        HttpUrlConnectionMessageSender sender = new HttpUrlConnectionMessageSender() {
            @Override
            protected void prepareConnection(HttpURLConnection connection) throws IOException {
                super.prepareConnection(connection);
                connection.setRequestProperty("Authorization", "Bearer " + tokens.getToken());
            }
        };
        sender.setConnectionTimeout(TIMEOUT);
        sender.setReadTimeout(TIMEOUT);

        WebServiceTemplate template = new WebServiceTemplate(cmsMarshaller);
        template.setDefaultUri(url);
        template.setMessageSender(sender);
        return template;
    }
}
