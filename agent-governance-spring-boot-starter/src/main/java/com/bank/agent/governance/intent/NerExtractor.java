package com.bank.agent.governance.intent;

import java.util.Map;

/**
 * 金融 NER 扩展点：行内可接入自有词典/实体识别服务，抽取卡号、产品名等实体。
 */
public interface NerExtractor {
    Map<String, String> extract(String query);
}
