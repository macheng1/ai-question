package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingCorrectionRepository {
    void insert(@Param("id") String id, @Param("owner") long owner, @Param("training") long training,
                @Param("name") String name, @Param("version") int version, @Param("kind") String kind,
                @Param("reason") String reason, @Param("request") String request, @Param("impact") String impact,
                @Param("expires") long expires);
    Map<String,Object> lock(@Param("id") String id, @Param("owner") long owner, @Param("training") long training);
    Map<String,Object> lockRecovery(@Param("id") String id, @Param("owner") long owner, @Param("training") long training);
    void complete(@Param("id") String id, @Param("result") String result);
    List<Map<String,Object>> history(@Param("owner") long owner, @Param("training") long training);
}
