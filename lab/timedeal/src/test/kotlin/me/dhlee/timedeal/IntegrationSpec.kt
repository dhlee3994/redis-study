package me.dhlee.timedeal

import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestExecutionListeners

/**
 * 통합 테스트의 공통 설정.
 */
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
@TestExecutionListeners(
    listeners = [TestClockResetListener::class],
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS,
)
@SpringBootTest(properties = ["timedeal.reconcile.enabled=false"])
abstract class IntegrationSpec(
    body: FunSpec.() -> Unit,
) : FunSpec(body)
