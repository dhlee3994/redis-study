package me.dhlee.timedeal

import org.springframework.beans.factory.getBean
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestContext
import org.springframework.test.context.TestExecutionListener
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 스프링 컨텍스트는 테스트 클래스끼리 공유되므로, 테스트가 끝날 때마다 TestClockResetListener가 되돌린다.
 */
class TestClock : Clock() {
    @Volatile
    private var fixed: Instant? = null

    fun fixAt(instant: Instant) {
        fixed = instant
    }

    fun reset() {
        fixed = null
    }

    override fun instant(): Instant = fixed ?: Instant.now()

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException("테스트 시계는 UTC만 지원한다")
}

@TestConfiguration(proxyBeanMethods = false)
class TestClockConfiguration {
    @Bean
    @Primary
    fun testClock(): TestClock = TestClock()
}

class TestClockResetListener : TestExecutionListener {
    override fun afterTestMethod(testContext: TestContext) {
        testContext.applicationContext.getBean<TestClock>().reset()
    }
}
