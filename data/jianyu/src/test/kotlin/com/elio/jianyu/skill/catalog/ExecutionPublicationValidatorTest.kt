package com.elio.jianyu.skill.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class ExecutionPublicationValidatorTest {
    private val base = OfficialSkillCatalogManifest(1, "jianyu-official-skill-catalog-v1", "test", emptyList())

    @Test fun fullManifestKeepsTheCatalogCountInItsDiagnostic() {
        val manifest = OfficialSkillExecutionPublicationManifest(
            2, "jianyu-official-skill-execution-manifest-v2", "test", emptyList(),
        )
        val issues = OfficialSkillCatalogParser.validateExecutionPublication(base, manifest)
        assertEquals("invalid_execution_manifest_size", issues.single().code)
        assertEquals("全量执行 Manifest 必须精确包含 44 项", issues.single().detail)
    }

    @Test fun legacyBatchStillUsesItsOwnLimits() {
        val batch = OfficialSkillExecutionPublicationManifest(
            1, "jianyu-official-skill-execution-batch-v1", "test", emptyList(),
        )
        val issues = OfficialSkillCatalogParser.validateExecutionPublication(base, batch)
        assertEquals("invalid_execution_batch_size", issues.single().code)
        assertEquals("首批执行发布必须包含 3～5 项", issues.single().detail)
    }
}
