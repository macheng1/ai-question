package com.aiquestion.repository;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingVideoCorrectionRepository {
    Boolean lockHasExam(@Param("id") long id, @Param("owner") long owner);
    List<Long> recipients(long id);
    List<Long> enteredExam(long id);
    record Progress(long sessionId, double seconds) {}
    List<java.util.Map<String,Object>> supplementalVideos(@Param("id") long id, @Param("owner") long owner);
    List<Progress> progress(long video);
    void credit(@Param("video") long video, @Param("session") long session, @Param("seconds") double seconds);
    int nextOrder(long id);
    int insertVideo(@Param("id") long id, @Param("name") String name, @Param("key") String key,
                    @Param("type") String type, @Param("sort") int sort, @Param("generated") GeneratedId generated);
    void exempt(@Param("video") long video, @Param("employees") List<Long> employees);
}
