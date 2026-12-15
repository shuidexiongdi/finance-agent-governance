package com.bank.agent.governance.skill;

import java.util.List;
import java.util.Optional;

/** 技能版本产物存储扩展点。生产可接资产平台或归档库。 */
public interface SkillArtifactStore {

    void save(SkillVersion version);

    /** 更新版本状态（灰度转正 / 归档），供原子切换使用。 */
    void updateStatus(String skillId, String version, SkillVersion.Status status);

    Optional<SkillVersion> find(String skillId, String version);

    List<SkillVersion> list(String skillId);

    List<SkillVersion> listAll();
}
