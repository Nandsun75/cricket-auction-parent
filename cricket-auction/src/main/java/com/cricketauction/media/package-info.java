/**
 * Media: player photos and other files, stored through the BlobStorage abstraction (MinIO locally, S3 or Azure Blob later).
 * <p>
 * Module rules: other modules may only use this module's public API in this package (services, DTOs,
 * events). Its {@code internal} sub-packages, tables and repositories are private to it.
 */
@org.springframework.modulith.ApplicationModule
package com.cricketauction.media;
