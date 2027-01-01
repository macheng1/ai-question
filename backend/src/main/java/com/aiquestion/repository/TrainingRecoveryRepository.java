package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Resolve the owner-scoped training first, then lock its learners in the same transaction when applying. */
@Mapper
public interface TrainingRecoveryRepository {
    Map<String, Object> training(@Param("owner") long owner, @Param("training") long training,
                                 @Param("lock") boolean lock);

    List<Map<String, Object>> learners(@Param("training") long training, @Param("currentVideo") long currentVideo,
                                       @Param("oldVideo") long oldVideo,
                                       @Param("lock") boolean lock);

    List<Map<String, Object>> corrections(@Param("training") long training);

    int exempt(@Param("video") long video, @Param("employee") long employee);

    int confirm(@Param("session") long session, @Param("employee") long employee, @Param("completedAt") long completedAt);

    int fillMissing(@Param("training") long training, @Param("employee") long employee, @Param("session") long session,
                    @Param("oldVideo") long oldVideo, @Param("currentVideo") long currentVideo,
                    @Param("seconds") double seconds, @Param("operation") String operation,
                    @Param("previous") String previous);

    int credit(@Param("training") long training, @Param("employee") long employee, @Param("session") long session,
               @Param("oldVideo") long oldVideo, @Param("currentVideo") long currentVideo,
               @Param("seconds") Double seconds, @Param("operation") String operation);
}
