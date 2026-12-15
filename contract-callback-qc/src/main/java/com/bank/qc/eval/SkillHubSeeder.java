package com.bank.qc.eval;

import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 阶段四-1：启动时把内置默认规则注册为 SkillsHub 的 v1 基线。
 * 之后所有版本变更（灰度/回滚/转正）都走管理端，基线只建一次。
 */
@Component
@Order(10)
public class SkillHubSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SkillHubSeeder.class);
    public static final String SKILL_ID = "qc.contract_review";

    private final SkillRegistry skillRegistry;
    private final QcRuleCatalog catalog;

    public SkillHubSeeder(SkillRegistry skillRegistry, QcRuleCatalog catalog) {
        this.skillRegistry = skillRegistry;
        this.catalog = catalog;
    }

    @Override
    public void run(ApplicationArguments args) {
        skillRegistry.bootstrap(SKILL_ID, catalog.defaultSpec(), "system-seeder");
        log.info("SkillsHub 技能基线就绪 skill={} active={}", SKILL_ID,
                skillRegistry.effective(SKILL_ID, null).get("version"));
    }
}
