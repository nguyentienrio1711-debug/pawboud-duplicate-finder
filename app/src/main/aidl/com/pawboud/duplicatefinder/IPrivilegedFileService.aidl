package com.pawboud.duplicatefinder;

interface IPrivilegedFileService {
    int getUid();
    int getPid();
    long startTraversal(
        in List<String> roots,
        long minSizeBytes,
        boolean includeEmptyFiles,
        boolean includeHiddenFiles,
        in List<String> excludedDirNames
    );
    List<String> nextBatch(long sessionId, int maxItems);
    void closeSession(long sessionId);
    String computePartialHash(String path, long size);
    String computeFullHash(String path);
    boolean areBytesEqual(String pathA, String pathB);
    String deleteFile(String path);
    void destroy();
}
