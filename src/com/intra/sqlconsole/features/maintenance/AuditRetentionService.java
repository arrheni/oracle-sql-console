package com.intra.sqlconsole.features.maintenance;

import com.intra.sqlconsole.features.executor.ExecutionRepository;
import com.intra.sqlconsole.platform.config.AppConfig;
import com.intra.sqlconsole.platform.log.StructuredLogger;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 审计保留策略：定期把过期审计记录搬到 APP_EXEC_LOG_ARCHIVE，避免 APP_EXEC_LOG 无限膨胀。
 *
 * <p>默认开启，每 24 小时跑一次，首次延迟一个周期（启动时不抢资源）。
 * 管理员也可以通过 {@code POST /api/admin/maintenance/archive} 手动触发。
 *
 * <p>归档是「搬迁」而不是删除：完整 SQL 原文仍然保留在归档表里，合规可查，
 * 只是热表（列表、统计、筛选）保持小体积。
 */
public final class AuditRetentionService implements AutoCloseable {

    private final AppConfig config;
    private final StructuredLogger logger;
    private final ScheduledExecutorService scheduler;

    public AuditRetentionService(AppConfig config, StructuredLogger logger) {
        this.config = config;
        this.logger = logger;
        boolean enabled = config.getBool("audit.retention.enabled", true);
        int hours = config.getInt("audit.retention.interval.hours", 24);
        if (enabled && hours > 0) {
            this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "audit-retention");
                t.setDaemon(true);
                return t;
            });
            // 首次延迟一个完整周期：启动阶段不与业务请求抢数据库资源
            this.scheduler.scheduleWithFixedDelay(this::runQuietly, hours, hours, TimeUnit.HOURS);
        } else {
            this.scheduler = null;
        }
    }

    /** 定时任务是否在跑（关闭时为 false，但手动触发仍然可用）。 */
    public boolean scheduled() {
        return scheduler != null;
    }

    /**
     * 立即执行一次归档。
     *
     * @param daysOverride 覆盖配置的保留天数；null 表示用配置值
     */
    public Map<String, Object> runOnce(Integer daysOverride) {
        int days = daysOverride != null ? daysOverride : config.getInt("audit.retention.days", 180);
        int batch = config.getInt("audit.retention.batch.size", 500);
        int maxBatches = config.getInt("audit.retention.max.batches", 200);
        Map<String, Object> result = ExecutionRepository.archiveOlderThan(days, batch, maxBatches);
        logger.info("audit_archived", StructuredLogger.fields(
                "keepDays", days,
                "archived", result.get("archived"),
                "batches", result.get("batches"),
                "cutoff", result.get("cutoff"),
                "truncated", result.get("truncated")));
        return result;
    }

    private void runQuietly() {
        try {
            runOnce(null);
        } catch (RuntimeException e) {
            // 定时任务里绝不能把异常抛出去，否则后续调度会被取消
            logger.error("audit_retention_failed", StructuredLogger.fields(), e);
        }
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
