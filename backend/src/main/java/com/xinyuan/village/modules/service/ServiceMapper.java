package com.xinyuan.village.modules.service;

import com.xinyuan.village.modules.service.entity.DirectoryItem;
import com.xinyuan.village.modules.service.entity.JobItem;
import com.xinyuan.village.modules.service.entity.TeaMeeting;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface ServiceMapper {

    @Select("SELECT * FROM biz_directory ORDER BY sort, id")
    List<DirectoryItem> directory();

    @Select("SELECT * FROM biz_job WHERE status = 1 ORDER BY sort, id")
    List<JobItem> jobs();

    @Select("SELECT * FROM biz_tea_meeting ORDER BY sort, id")
    List<TeaMeeting> teaMeetings();

    @Select("SELECT * FROM biz_tea_meeting WHERE id = #{id}")
    TeaMeeting teaMeetingById(String id);

    @Select("SELECT meeting_id FROM biz_tea_signup WHERE user_id = #{userId}")
    List<String> signedMeetingIds(String userId);

    @Select("SELECT COUNT(*) FROM biz_tea_signup WHERE meeting_id = #{meetingId} AND user_id = #{userId}")
    int countTeaSignup(@Param("meetingId") String meetingId, @Param("userId") String userId);

    @Insert("INSERT INTO biz_tea_signup (id, meeting_id, user_id, user_name, phone) " +
            "VALUES (#{id}, #{meetingId}, #{userId}, #{userName}, #{phone})")
    void insertTeaSignup(@Param("id") String id,
                         @Param("meetingId") String meetingId,
                         @Param("userId") String userId,
                         @Param("userName") String userName,
                         @Param("phone") String phone);

    @Delete("DELETE FROM biz_tea_signup WHERE meeting_id = #{meetingId} AND user_id = #{userId}")
    int deleteTeaSignup(@Param("meetingId") String meetingId, @Param("userId") String userId);

    @Update("UPDATE biz_tea_meeting SET joined = joined + 1 WHERE id = #{id} AND joined < total")
    int incrementTeaJoined(String id);

    @Update("UPDATE biz_tea_meeting SET joined = GREATEST(0, joined - 1) WHERE id = #{id}")
    int decrementTeaJoined(String id);
}
