#include "TDSCarKitCrypto.h"
#import "DirectAccessoryTransport.h"

#include "ikcp.h"

#include <stdbool.h>
bool tds_set_system_volume(float volume);

#include <stddef.h>
#include <stdint.h>
struct CWCarLinkSession;
struct CWCarLinkSession *cw_clink_open(const char *head_unit, const char *local, const char *directory);
bool cw_clink_format(struct CWCarLinkSession *session, const uint8_t *data, size_t length, uint32_t fps);
void cw_clink_video(struct CWCarLinkSession *session, const uint8_t *data, size_t length, int64_t pts, bool key);
size_t cw_clink_poll(struct CWCarLinkSession *session, uint8_t *target, size_t capacity);
void cw_clink_reply(struct CWCarLinkSession *session, const char *value);
void cw_clink_close(struct CWCarLinkSession *session);
struct CWVehicleSession;
// 三个字符串必须非 NULL、为 NUL 结尾的 UTF-8，只在调用期间借用。
// auth_port 是网络建链返回的非零配对端口；失败返回 NULL，成功句柄由调用方用 cw_vehicle_close 释放。
struct CWVehicleSession *cw_vehicle_open(const char *head_unit, const char *local, const char *directory, uint16_t auth_port);
bool cw_vehicle_format(struct CWVehicleSession *session, const uint8_t *data, size_t length, uint32_t fps);
void cw_vehicle_video(struct CWVehicleSession *session, const uint8_t *data, size_t length, int64_t pts, bool key);
size_t cw_vehicle_poll(struct CWVehicleSession *session, uint8_t *target, size_t capacity);
void cw_vehicle_reply(struct CWVehicleSession *session, const char *value);
void cw_vehicle_close(struct CWVehicleSession *session);
// begin_close 幂等；等待只允许在接收队列调用；释放前仍可读取关闭期间的脱敏诊断。
void cw_vehicle_begin_close(struct CWVehicleSession *session);
bool cw_vehicle_wait_closed(struct CWVehicleSession *session, uint32_t timeout_ms);
bool cw_vehicle_is_retiring(void);
