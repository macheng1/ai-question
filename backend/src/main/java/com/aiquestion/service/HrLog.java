package com.aiquestion.service;

import com.aiquestion.common.BackendLogContext;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Scope background diagnostics to a trusted enterprise without changing request or worker thread state. */
final class HrLog {
  private static final org.slf4j.Logger log = LoggerFactory.getLogger(HrLog.class);

  private HrLog() {}

  static void info(long owner, String format, Object... values) {
    try (var scope = BackendLogContext.forOwner(owner)) { log.info(format, values); }
  }

  static void warn(long owner, String format, Object... values) {
    try (var scope = BackendLogContext.forOwner(owner)) { log.warn(format, values); }
  }

  static void transaction(long owner, String operation, String reference) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override public void afterCompletion(int status) {
        if (status == STATUS_COMMITTED) info(owner, "hr.transaction committed operation={} ref={}", operation, reference);
        else warn(owner, "hr.transaction incomplete operation={} ref={} status={}", operation, reference, status);
      }
    });
  }
}
