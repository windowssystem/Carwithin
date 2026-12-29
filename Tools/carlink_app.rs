// QiYuan Link 单应用目录。字段依据公开 MiAuto 0.1.4 中 UCarProto 的字段常量和成员类型。
// 只登记本 App 提供的 CarPlay 画面，不枚举或启动 iOS 上的其他应用。
use crate::{protocol::{FieldValue as V, Fields}, require, Result};
use std::{collections::BTreeMap, time::{SystemTime, UNIX_EPOCH}};

pub const APP_ID: u64 = 1001; // 本连接内稳定的应用编号，与其他应用及身份资源无关。
const PACKAGE: &str = "com.hanlinzhou.SameDeviceCarPlayPoC";
const LABEL: &str = "CarWithin";
const CATEGORY: u64 = 14; // AppCategory.SYSTEM，登记为本 App 的车载入口。
const ICON: &[u8] = include_bytes!("qiyuan_icon.png"); // 编译期只读 PNG；生成步骤限制为 128 像素、64 KiB 内。

#[derive(Default)]
pub struct Catalog {
    active: Option<(u64, u64)>, // 当前 displayMode、应用状态；STOP 清空，PAUSE 保留供恢复。
}

fn fields(values: impl IntoIterator<Item = (u32, V)>) -> Result<Vec<u8>> {
    Fields(values.into_iter().collect::<BTreeMap<_, _>>()).encode()
}

/// 编码单应用列表正文；外层加密、消息类型及请求序号由 Owner 负责。
pub fn list() -> Result<Vec<u8>> {
    let app = fields([(1, V::Varint(APP_ID)), (2, V::Bytes(LABEL.as_bytes().to_vec())), (3, V::Varint(CATEGORY))])?;
    fields([(1, V::Varint(1)), (2, V::Bytes(app))])
}

// 请求字段 2 为 repeated int32，可采用 packed 或普通 varint；最多接收 32 个编号、16 KiB。
fn requested_ids(body: &[u8]) -> Result<Vec<u64>> {
    require(body.len() <= 16_384, "app_request_too_large")?;
    fn number(body: &[u8], at: &mut usize) -> Result<u64> {
        let mut value = 0;
        for shift in (0..=63).step_by(7) {
            let byte = *body.get(*at).ok_or("truncated_app_request")?;
            *at += 1;
            require(shift < 63 || byte <= 1, "app_varint_overflow")?;
            value |= u64::from(byte & 127) << shift;
            if byte & 128 == 0 { return Ok(value); }
        }
        Err("app_varint_overflow".into())
    }
    let mut at = 0;
    let mut ids = Vec::new();
    while at < body.len() {
        let tag = number(body, &mut at)?;
        require(tag >> 3 > 0 && tag >> 3 < 1 << 29, "invalid_app_field")?;
        match tag & 7 {
            0 => {
                let value = number(body, &mut at)?;
                if tag >> 3 == 2 { ids.push(value); }
            }
            1 | 2 | 5 => {
                let size = match tag & 7 { 1 => 8, 5 => 4, _ => usize::try_from(number(body, &mut at)?)? };
                require(size <= body.len() - at, "truncated_app_request")?;
                let end = at + size;
                if tag >> 3 == 2 {
                    require(tag & 7 == 2, "invalid_app_id_type")?;
                    while at < end {
                        ids.push(number(&body[..end], &mut at)?);
                        require(ids.len() <= 32, "too_many_app_ids")?;
                    }
                } else { at = end; }
            }
            _ => return Err("invalid_app_wire_type".into()),
        }
        require(ids.len() <= 32, "too_many_app_ids")?;
    }
    Ok(ids)
}

/// 按请求编号编码详情；无编号表示查询全部，只有未知编号时回复空目录，不输出请求内容。
pub fn detail(body: &[u8]) -> Result<Vec<u8>> {
    let ids = requested_ids(body)?;
    if !ids.is_empty() && !ids.contains(&APP_ID) { return fields([(1, V::Varint(0))]); }
    let app = fields([
        (1, V::Varint(APP_ID)), (2, V::Bytes(LABEL.as_bytes().to_vec())),
        (3, V::Varint(CATEGORY)), (4, V::Bytes(PACKAGE.as_bytes().to_vec())), (5, V::Bytes(ICON.to_vec())),
    ])?;
    fields([(1, V::Varint(1)), (2, V::Bytes(app))])
}

// 状态时间采用 UNIX 毫秒，接收端时间语义仍待实车核对；displayMode 沿用本轮车机请求。
fn state(mode: u64, value: u64) -> Result<Vec<u8>> {
    let millis = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_millis().min(u64::MAX as u128) as u64;
    fields([(1, V::Varint(APP_ID)), (2, V::Varint(u64::from(value == 0 || value == 3))),
        (3, V::Varint(mode)), (4, V::Varint(value)), (5, V::Varint(millis))])
}

impl Catalog {
    /// 返回应用状态及是否请求关键帧；未知应用／动作不执行，错误负载不改变当前状态。
    pub fn invoke(&mut self, body: &[u8]) -> Result<Option<(Vec<u8>, bool)>> {
        require(body.len() <= 16_384, "app_request_too_large")?;
        let f = Fields::decode(body)?;
        if f.number(1)? != APP_ID { return Ok(None); }
        if f.0.contains_key(&2) {
            let package = f.bytes(2)?;
            // 显式空字符串与 proto 默认省略字段等价；非空包名必须匹配本 App。
            if !package.is_empty() && package != PACKAGE.as_bytes() { return Ok(None); }
        }
        let action = f.number(3)?;
        let mode = f.number(4)?;
        require(mode <= u64::from(u32::MAX), "invalid_app_mode")?;
        let value = match action {
            0..=3 => action,
            4 => self.active.map_or(1, |(_, state)| state), // UPDATE 并非状态枚举的 DESTROYED。
            _ => return Ok(None),
        };
        let response = state(mode, value)?;
        self.active = if value == 1 { None } else { Some((mode, value)) };
        Ok(Some((response, value == 0 || value == 3)))
    }

    /// 车机前后台切换只同步本应用状态；停止后不因收到前台通知而自行重启应用。
    pub fn foreground(&mut self, show: bool) -> Result<Option<Vec<u8>>> {
        let Some((mode, _)) = self.active else { return Ok(None); };
        let value = if show { 3 } else { 2 };
        self.active = Some((mode, value));
        state(mode, value).map(Some)
    }

    /// 正常退出前发送 DESTROYED，清除本轮可见状态；写出不代表车机已经收起窗口。
    pub fn withdraw(&mut self) -> Result<Option<Vec<u8>>> {
        let Some((mode, _)) = self.active.take() else { return Ok(None); };
        state(mode, 4).map(Some)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn qiyuan_catalog_list_and_icon_have_real_protocol_fields() {
        let list = Fields::decode(&list().unwrap()).unwrap();
        assert_eq!(list.number(1).unwrap(), 1);
        let app = Fields::decode(list.bytes(2).unwrap()).unwrap();
        assert_eq!(app.number(1).unwrap(), APP_ID);
        let detail = Fields::decode(&detail(&[8, 1, 18, 2, 0xe9, 7]).unwrap()).unwrap();
        let app = Fields::decode(detail.bytes(2).unwrap()).unwrap();
        assert_eq!(app.bytes(4).unwrap(), PACKAGE.as_bytes());
        assert!(app.bytes(5).unwrap().starts_with(b"\x89PNG\r\n\x1a\n"));
        assert!(app.bytes(5).unwrap().len() <= 65_536);
    }
    #[test]
    fn qiyuan_detail_accepts_both_repeated_encodings_and_rejects_truncation() {
        assert_eq!(requested_ids(&[16, 0xe9, 7, 16, 2]).unwrap(), vec![1001, 2]);
        assert_eq!(requested_ids(&[18, 3, 0xe9, 7, 2]).unwrap(), vec![1001, 2]);
        assert!(requested_ids(&[18, 1, 0x80]).is_err());
        assert!(requested_ids(&[16, 0x80]).is_err());
        assert!(requested_ids(&[16, 1].repeat(33)).is_err());
        assert_eq!(Fields::decode(&detail(&[16, 2]).unwrap()).unwrap().number(1).unwrap(), 0);
    }
    #[test]
    fn qiyuan_invoke_transitions_echo_mode_and_do_not_restart_after_stop() {
        let mut catalog = Catalog::default();
        let invoke = |action, mode| fields([(1,V::Varint(APP_ID)),(3,V::Varint(action)),(4,V::Varint(mode))]).unwrap();
        for (action, show) in [(0,1),(2,0),(3,1),(4,1),(1,0),(4,0)] {
            let (body, keyframe) = catalog.invoke(&invoke(action,3)).unwrap().unwrap();
            let fields = Fields::decode(&body).unwrap();
            assert_eq!(fields.number(2).unwrap(), show);
            assert_eq!(fields.number(3).unwrap(), 3);
            assert_eq!(keyframe, show == 1);
            assert!(fields.number(5).unwrap() > 0);
        }
        assert!(catalog.foreground(true).unwrap().is_none());
        catalog.invoke(&invoke(0,3)).unwrap();
        assert_eq!(Fields::decode(&catalog.withdraw().unwrap().unwrap()).unwrap().number(4).unwrap(),4);
        assert!(catalog.withdraw().unwrap().is_none());
        assert!(catalog.invoke(&fields([(1,V::Varint(9))]).unwrap()).unwrap().is_none());
        assert!(catalog.invoke(&fields([(1,V::Varint(APP_ID)),(2,V::Bytes(b"other.app".to_vec()))]).unwrap()).unwrap().is_none());
        assert!(catalog.foreground(true).unwrap().is_none());
        assert!(catalog.invoke(&fields([(1,V::Varint(APP_ID)),(2,V::Bytes(vec![]))]).unwrap()).unwrap().is_some());
    }
}
