package me.dhlee.timedeal

import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

@SpringBootTest
@Import(TestcontainersConfiguration::class)
@ApplyExtension(SpringExtension::class)
class TimedealApplicationTests :
    FunSpec({
        test("컨텍스트가 뜬다") {}
    })
