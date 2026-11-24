package me.dhlee.timedeal

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {
    @Bean
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer = PostgreSQLContainer(image("POSTGRES_IMAGE"))

    @Bean
    @ServiceConnection(name = "redis")
    fun redisContainer(): GenericContainer<*> =
        GenericContainer(image("REDIS_IMAGE"))
            .withExposedPorts(6379)

    private fun image(key: String): DockerImageName =
        DockerImageName.parse(
            requireNotNull(System.getProperty(key)) {
                "$key 시스템 프로퍼티가 없습니다. Gradle로 테스트를 실행하세요. .env가 없으면 cp .env.example .env 를 실행하세요."
            },
        )
}
