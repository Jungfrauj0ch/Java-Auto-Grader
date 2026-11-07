package ui.javelit;

import config.AppConfig;

/** Configurable display, template-upload and local download limits. */
public record ReportSettings(int previewBytes, int maxUploadBytes, int downloadLifetimeSeconds,
        int maxDownloadLinks) {
    private static final int DEFAULT_PREVIEW_BYTES = 2 * 1024 * 1024;
    private static final int DEFAULT_MAX_UPLOAD_BYTES = 2 * 1024 * 1024;
    private static final int DEFAULT_DOWNLOAD_LIFETIME_SECONDS = 30 * 60;
    private static final int DEFAULT_MAX_DOWNLOAD_LINKS = 64;

    public ReportSettings {
        if (previewBytes <= 0 || previewBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("ui.report.preview.bytes must be between 1 and "
                    + (Integer.MAX_VALUE - 1) + ".");
        }
        if (maxUploadBytes <= 0 || downloadLifetimeSeconds <= 0 || maxDownloadLinks <= 0) {
            throw new IllegalArgumentException("Report upload and download limits must be positive.");
        }
    }

    public static ReportSettings from(AppConfig config) {
        return new ReportSettings(
                config.positiveInt("ui.report.preview.bytes", DEFAULT_PREVIEW_BYTES),
                config.positiveInt("ui.scoresheet.max.upload.bytes", DEFAULT_MAX_UPLOAD_BYTES),
                config.positiveInt("ui.download.lifetime.seconds", DEFAULT_DOWNLOAD_LIFETIME_SECONDS),
                config.positiveInt("ui.download.max.links", DEFAULT_MAX_DOWNLOAD_LINKS));
    }
}
