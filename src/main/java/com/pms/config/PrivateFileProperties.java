package com.pms.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Private file storage settings (application.yml {@code oklyx.private-file.*}, FEATURE_2612_19 / D26). */
@Component
@ConfigurationProperties(prefix = "oklyx.private-file")
@Getter
@Setter
public class PrivateFileProperties {

    /** Private bucket name. Blank = no private storage: nothing is fetched or stored. */
    private String bucket = "";
}
