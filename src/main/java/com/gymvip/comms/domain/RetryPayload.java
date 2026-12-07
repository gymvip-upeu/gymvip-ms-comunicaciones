package com.gymvip.comms.domain;

import java.util.List;
import java.util.Map;

/** Content snapshot used to repeat the original channel, template and variables. */
public record RetryPayload(ChannelType channel,String templateName,String language,
                           List<String> parameters,String subject,Map<String,Object> variables) {}
