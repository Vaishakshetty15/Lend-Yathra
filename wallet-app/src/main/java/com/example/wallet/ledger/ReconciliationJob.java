package com.example.wallet.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Runs reconciliation on a schedule. Set the cron to "-" to turn it off. */
@Configuration
@EnableScheduling
class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final ReconciliationService reconciliation;

    ReconciliationJob(ReconciliationService reconciliation) { this.reconciliation = reconciliation; }

    @Scheduled(cron = "${ledger.reconciliation.cron}")
    void run() {
        ReconciliationReport report = reconciliation.reconcile();
        if (report.isClean()) {
            log.info("reconciliation clean: debits=credits={}", report.totalDebits());
            return;
        }
        log.error("reconciliation FAILED: debits={} credits={} driftedWallets={}",
                report.totalDebits(), report.totalCredits(), report.drifted().size());
        report.drifted().forEach(d -> log.error("wallet drift: walletId={} cached={} postings={}",
                d.walletId(), d.cachedBalance(), d.postedBalance()));
    }
}
