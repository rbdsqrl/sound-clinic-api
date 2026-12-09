package com.simplehearing.push;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.push")
public class PushProperties {

    private String vapidPublicKey = "";
    private String vapidPrivateKey = "";
    private String subject = "mailto:noreply@simplehearing.com";

    public String getVapidPublicKey() { return vapidPublicKey; }
    public void setVapidPublicKey(String v) { this.vapidPublicKey = v; }
    public String getVapidPrivateKey() { return vapidPrivateKey; }
    public void setVapidPrivateKey(String v) { this.vapidPrivateKey = v; }
    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }

    public boolean isConfigured() {
        return vapidPublicKey != null && !vapidPublicKey.isBlank()
                && vapidPrivateKey != null && !vapidPrivateKey.isBlank();
    }
}
