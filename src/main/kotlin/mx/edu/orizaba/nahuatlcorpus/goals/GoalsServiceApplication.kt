package mx.edu.orizaba.nahuatlcorpus.goals

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
class GoalsServiceApplication

fun main(args: Array<String>) {
    runApplication<GoalsServiceApplication>(*args)
}
