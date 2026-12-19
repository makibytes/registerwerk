package de.makibytes.registerwerk.registertransfer.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Carries running key migrations forward and looks for movements nobody asked the registry for. */
@Component
class HolderKeyMigrationJob {

    private final HolderKeyMigrationService migrations;
    private final RegisterDivergenceMonitor divergences;

    HolderKeyMigrationJob(HolderKeyMigrationService migrations, RegisterDivergenceMonitor divergences) {
        this.migrations = migrations;
        this.divergences = divergences;
    }

    @Scheduled(fixedDelayString = "${registerwerk.register.divergence.interval:PT1M}", initialDelayString = "PT1M")
    @SchedulerLock(name = "holderKeyMigrationJob", lockAtMostFor = "PT10M")
    void run() {
        migrations.progressAll();
        divergences.scan();
    }
}
