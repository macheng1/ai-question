package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.NotificationService;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/notifications")
public class NotificationController {
  public record ReadSelection(List<Long> ids) {}
  public record DailySelection(String date, List<Long> ids) {
    LocalDate day() {
      if (date == null) return null;
      try {
        if (date.length() == 10) return LocalDate.parse(date);
      } catch (DateTimeParseException ignored) {
        // 日期不合法时不能回退到跨日标记。
      }
      throw new BusinessException(ErrorCode.BAD_REQUEST, "通知日期无效");
    }
  }

  private final NotificationService service;

  public NotificationController(NotificationService service) {
    this.service = service;
  }

  // 当前管理员账号 ID 同时是企业 ID，两者均由管理端登录身份确定。
  @GetMapping("/daily")
  public ApiResponse<NotificationService.DailyPage> daily(
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int pageSize) {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.daily(admin, admin, page, pageSize));
  }

  @GetMapping("/daily/unread-count")
  public ApiResponse<NotificationService.Unread> dailyUnreadCount() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.dailyUnreadCount(admin, admin));
  }

  @GetMapping("/daily/unread-ids")
  public ApiResponse<NotificationService.UnreadSnapshot> dailyUnreadIds() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.dailyUnreadIds(admin, admin));
  }

  @PostMapping("/daily/read")
  public ApiResponse<NotificationService.Unread> markDailyRead(@RequestBody(required = false) DailySelection selection) {
    long admin = ManagementAccess.userId();
    if (selection == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择需要标记的通知");
    return ApiResponse.ok(service.markDailyRead(admin, admin, selection.day(), selection.ids()));
  }

  // 保留按当天、按批次查询的旧接口，兼容已打开的管理端页面。
  @GetMapping("/today")
  public ApiResponse<NotificationService.Today> today() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.today(admin, admin));
  }

  @GetMapping("/today/unread-count")
  public ApiResponse<NotificationService.Unread> todayUnreadCount() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.todayUnreadCount(admin, admin));
  }

  @PostMapping("/today/read")
  public ApiResponse<NotificationService.Unread> markTodayRead(@RequestBody(required = false) ReadSelection selection) {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.markTodayRead(admin, admin, selection == null ? null : selection.ids()));
  }

  @GetMapping("/unread-count")
  public ApiResponse<NotificationService.Unread> unreadCount() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.unreadCount(admin, admin));
  }

  @GetMapping("/unread-ids")
  public ApiResponse<List<String>> unreadIds() {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.unreadIds(admin, admin));
  }

  @GetMapping
  public ApiResponse<NotificationService.Page> list(
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int pageSize) {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.list(admin, admin, page, pageSize));
  }

  @PostMapping("/{id}/read")
  public ApiResponse<NotificationService.Unread> markRead(@PathVariable long id) {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.markRead(admin, admin, id));
  }

  @PostMapping("/read-all")
  public ApiResponse<NotificationService.Unread> markAllRead(@RequestBody(required = false) ReadSelection selection) {
    long admin = ManagementAccess.userId();
    return ApiResponse.ok(service.markAllRead(admin, admin, selection == null ? null : selection.ids()));
  }
}
