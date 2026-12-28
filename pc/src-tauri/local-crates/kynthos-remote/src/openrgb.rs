//! A small own client for the OpenRGB SDK server (TCP 6742). It is written from the published
//! network protocol and does not use the GPL `openrgb` crates; OpenRGB itself is a separate
//! program that the user installs, Kynthos only talks to it.
//!
//! Only what Kynthos needs: say hello, count the devices, learn each device's name, type, LED count
//! and modes (with their speed, brightness and colour limits), switch a device to one of its own
//! hardware modes (UPDATEMODE) and send per LED colours. Everything is little endian.

use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;

pub const SDK_PORT: u16 = 6742;
const MAGIC: &[u8; 4] = b"ORGB";
const HEADER_LEN: usize = 16;
/// The newest protocol version this client speaks. Protocol 6 (unique device ids, per zone modes)
/// is not implemented, so a newer server is asked to talk protocol 5.
const CLIENT_PROTOCOL: u32 = 5;
const IO_TIMEOUT: Duration = Duration::from_secs(3);
/// A device description is a few KB; refuse absurd sizes from a wrong program on the port.
const MAX_PACKET: u32 = 4 * 1024 * 1024;

pub const ID_REQUEST_CONTROLLER_COUNT: u32 = 0;
pub const ID_REQUEST_CONTROLLER_DATA: u32 = 1;
pub const ID_REQUEST_PROTOCOL_VERSION: u32 = 40;
pub const ID_SET_CLIENT_NAME: u32 = 50;
pub const ID_UPDATE_LEDS: u32 = 1050;
pub const ID_UPDATE_ZONE_LEDS: u32 = 1051;
pub const ID_RESIZE_ZONE: u32 = 1000;
pub const ID_SET_CUSTOM_MODE: u32 = 1100;
pub const ID_UPDATE_MODE: u32 = 1101;
pub const ID_SAVE_MODE: u32 = 1102;
const ID_DEVICE_LIST_UPDATED: u32 = 100;

/// Mode flag bits (OpenRGB `MODE_FLAG_*`).
pub const FLAG_HAS_SPEED: u32 = 1 << 0;
pub const FLAG_HAS_BRIGHTNESS: u32 = 1 << 4;
/// Mode colour modes (OpenRGB `MODE_COLORS_*`).
pub const COLORS_NONE: u32 = 0;
pub const COLORS_PER_LED: u32 = 1;
pub const COLORS_MODE_SPECIFIC: u32 = 2;
pub const COLORS_RANDOM: u32 = 3;
/// Device type of a graphics card and of a motherboard (OpenRGB `DEVICE_TYPE_*`).
pub const DEVICE_TYPE_MOTHERBOARD: u32 = 0;
pub const DEVICE_TYPE_GPU: u32 = 2;
/// A zone type that can hold a chosen number of LEDs (an addressable header) is "linear".
pub const ZONE_LINEAR: u32 = 1;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Device {
    pub index: u32,
    pub name: String,
    pub device_type: u32,
    pub led_count: usize,
    pub zones: Vec<Zone>,
    pub modes: Vec<Mode>,
    pub active_mode: i32,
}

/// One hardware mode of a device, as the server describes it. The limits (`*_min`, `*_max`) say
/// what the device accepts; `speed`, `brightness`, `direction`, `color_mode` and `colors` are
/// the current values. Note that `speed_min` is the slowest end even when it is the bigger number.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Mode {
    pub name: String,
    /// Only on the wire before protocol 6, but the server wants it back in UPDATEMODE.
    pub value: i32,
    pub flags: u32,
    pub speed_min: u32,
    pub speed_max: u32,
    pub brightness_min: u32,
    pub brightness_max: u32,
    pub colors_min: u32,
    pub colors_max: u32,
    pub speed: u32,
    pub brightness: u32,
    pub direction: u32,
    pub color_mode: u32,
    pub colors: Vec<[u8; 3]>,
}

impl Mode {
    pub fn has_speed(&self) -> bool {
        self.flags & FLAG_HAS_SPEED != 0
    }

    pub fn has_brightness(&self) -> bool {
        self.flags & FLAG_HAS_BRIGHTNESS != 0
    }

    /// The mode as the protocol lays it out (used by UPDATEMODE and SAVEMODE) for `version`.
    pub fn encode(&self, version: u32) -> Vec<u8> {
        let mut b = Vec::new();
        let name = self.name.as_bytes();
        b.extend_from_slice(&((name.len() + 1) as u16).to_le_bytes());
        b.extend_from_slice(name);
        b.push(0);
        if version < 6 {
            b.extend_from_slice(&self.value.to_le_bytes());
        }
        let mut words = vec![self.flags, self.speed_min, self.speed_max];
        if version >= 3 {
            words.extend([self.brightness_min, self.brightness_max]);
        }
        words.extend([self.colors_min, self.colors_max, self.speed]);
        if version >= 3 {
            words.push(self.brightness);
        }
        words.extend([self.direction, self.color_mode]);
        for w in words {
            b.extend_from_slice(&w.to_le_bytes());
        }
        b.extend_from_slice(&(self.colors.len() as u16).to_le_bytes());
        for c in &self.colors {
            b.extend_from_slice(&[c[0], c[1], c[2], 0]);
        }
        b
    }
}

/// The payload of UPDATEMODE / SAVEMODE: total size, mode index, then the mode.
pub fn update_mode_payload(mode_index: u32, mode: &Mode, version: u32) -> Vec<u8> {
    let data = mode.encode(version);
    let size = 4 + 4 + data.len();
    let mut out = Vec::with_capacity(size);
    out.extend_from_slice(&(size as u32).to_le_bytes());
    out.extend_from_slice(&mode_index.to_le_bytes());
    out.extend_from_slice(&data);
    out
}

/// One zone of a device: an addressable header has `leds_min < leds_max` and may be empty.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Zone {
    pub name: String,
    pub kind: u32,
    pub leds_min: u32,
    pub leds_max: u32,
    pub leds_count: u32,
}

impl Zone {
    /// A resizable addressable zone that nothing was told to fill: its LEDs stay dark.
    pub fn is_empty_header(&self) -> bool {
        self.kind == ZONE_LINEAR && self.leds_count == 0 && self.leds_max > self.leds_min
    }
}

#[derive(Debug)]
pub struct OpenRgb {
    stream: TcpStream,
    version: u32,
    device_list_stale: bool,
    pub devices: Vec<Device>,
}

pub fn packet(dev: u32, id: u32, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(HEADER_LEN + payload.len());
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&dev.to_le_bytes());
    out.extend_from_slice(&id.to_le_bytes());
    out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    out.extend_from_slice(payload);
    out
}

/// The payload of `RGBCONTROLLER_UPDATELEDS`: total size, colour count, then r g b 0 per LED.
pub fn update_leds_payload(colors: &[[u8; 3]]) -> Vec<u8> {
    let size = 4 + 2 + colors.len() * 4;
    let mut out = Vec::with_capacity(size);
    out.extend_from_slice(&(size as u32).to_le_bytes());
    out.extend_from_slice(&(colors.len() as u16).to_le_bytes());
    for c in colors {
        out.extend_from_slice(&[c[0], c[1], c[2], 0]);
    }
    out
}

/// The payload of `RGBCONTROLLER_UPDATEZONELEDS` (ID 1051): total size, zone index, colour count,
/// then r g b 0 per LED.
pub fn update_zone_leds_payload(zone_index: u32, colors: &[[u8; 3]]) -> Vec<u8> {
    let size = 4 + 4 + 2 + colors.len() * 4;
    let mut out = Vec::with_capacity(size);
    out.extend_from_slice(&(size as u32).to_le_bytes());
    out.extend_from_slice(&zone_index.to_le_bytes());
    out.extend_from_slice(&(colors.len() as u16).to_le_bytes());
    for c in colors {
        out.extend_from_slice(&[c[0], c[1], c[2], 0]);
    }
    out
}

/// Returns `(zone_index, led_offset, led_count)` for each zone of `device`.
/// When `device.zones` is empty and `device.led_count > 0`, returns one span `(0, 0, led_count)`.
pub fn zone_led_offsets(device: &Device) -> Vec<(u32, usize, usize)> {
    if device.zones.is_empty() {
        return if device.led_count > 0 {
            vec![(0, 0, device.led_count)]
        } else {
            Vec::new()
        };
    }
    let mut out = Vec::with_capacity(device.zones.len());
    let mut offset = 0usize;
    for (idx, zone) in device.zones.iter().enumerate() {
        let count = zone.leds_count as usize;
        out.push((idx as u32, offset, count));
        offset = offset.saturating_add(count);
    }
    out
}

/// A forward-only reader over a device description; every read fails softly at the end.
struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Reader { data, pos: 0 }
    }

    fn skip(&mut self, n: usize) -> Option<()> {
        let end = self.pos.checked_add(n)?;
        if end > self.data.len() {
            return None;
        }
        self.pos = end;
        Some(())
    }

    fn u16(&mut self) -> Option<u16> {
        let b = self.data.get(self.pos..self.pos.checked_add(2)?)?;
        self.pos += 2;
        Some(u16::from_le_bytes([b[0], b[1]]))
    }

    fn u32(&mut self) -> Option<u32> {
        let b = self.data.get(self.pos..self.pos.checked_add(4)?)?;
        self.pos += 4;
        Some(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    /// A string with a `u16` length (which counts the NUL) in front.
    fn string(&mut self) -> Option<String> {
        let len = usize::from(self.u16()?);
        let bytes = self.data.get(self.pos..self.pos.checked_add(len)?)?;
        self.pos += len;
        let text = bytes.split(|b| *b == 0).next().unwrap_or_default();
        Some(String::from_utf8_lossy(text).into_owned())
    }
}

/// What Kynthos needs from a device description.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Description {
    pub name: String,
    pub device_type: u32,
    pub led_count: usize,
    pub zones: Vec<Zone>,
    pub modes: Vec<Mode>,
    pub active_mode: i32,
}

impl<'a> Reader<'a> {
    fn i32(&mut self) -> Option<i32> {
        self.u32().map(|v| v as i32)
    }
}

fn read_mode(r: &mut Reader, version: u32) -> Option<Mode> {
    let name = r.string()?;
    let value = if version < 6 { r.i32()? } else { 0 };
    let flags = r.u32()?;
    let speed_min = r.u32()?;
    let speed_max = r.u32()?;
    let (brightness_min, brightness_max) = if version >= 3 {
        (r.u32()?, r.u32()?)
    } else {
        (0, 0)
    };
    let colors_min = r.u32()?;
    let colors_max = r.u32()?;
    let speed = r.u32()?;
    let brightness = if version >= 3 { r.u32()? } else { 0 };
    let direction = r.u32()?;
    let color_mode = r.u32()?;
    let count = usize::from(r.u16()?);
    let mut colors = Vec::with_capacity(count);
    for _ in 0..count {
        let b = r.data.get(r.pos..r.pos.checked_add(4)?)?;
        colors.push([b[0], b[1], b[2]]);
        r.pos += 4;
    }
    Some(Mode {
        name,
        value,
        flags,
        speed_min,
        speed_max,
        brightness_min,
        brightness_max,
        colors_min,
        colors_max,
        speed,
        brightness,
        direction,
        color_mode,
        colors,
    })
}

fn read_zone(r: &mut Reader, version: u32) -> Option<Zone> {
    let name = r.string()?;
    let kind = r.u32()?;
    let leds_min = r.u32()?;
    let leds_max = r.u32()?;
    let leds_count = r.u32()?;
    let matrix_len = usize::from(r.u16()?);
    r.skip(matrix_len)?; // height, width and the map, all inside this length
    if version >= 4 {
        for _ in 0..r.u16()? {
            r.string()?; // segment name
            r.skip(4 * 3)?; // type, start index, led count
            if version >= 6 {
                let len = usize::from(r.u16()?);
                r.skip(len)?;
                r.skip(4)?; // segment flags
            }
        }
    }
    if version >= 5 {
        r.skip(4)?; // zone flags
    }
    Some(Zone {
        name,
        kind,
        leds_min,
        leds_max,
        leds_count,
    })
}

/// Parses a device description (the payload of a controller data answer) for protocol
/// `version` (0 to 5; Kynthos asks for no more). Returns the name and the LED count.
pub fn parse_description(blob: &[u8], version: u32) -> Option<Description> {
    let mut r = Reader::new(blob);
    r.skip(4)?; // data size
    let device_type = r.u32()?;
    let name = r.string()?;
    if version >= 1 {
        r.string()?; // vendor
    }
    for _ in 0..4 {
        r.string()?; // description, version, serial, location
    }
    let mode_count = r.u16()?;
    let active_mode = r.i32()?;
    let mut modes = Vec::with_capacity(usize::from(mode_count));
    for _ in 0..mode_count {
        modes.push(read_mode(&mut r, version)?);
    }
    let mut zones = Vec::new();
    for _ in 0..r.u16()? {
        zones.push(read_zone(&mut r, version)?);
    }
    let led_count = usize::from(r.u16()?);
    // The LED list is not needed: its entries are a name and (before protocol 6) a value, and
    // the controller's colour list that follows is as long as the LED list.
    for _ in 0..led_count {
        r.string()?;
        r.skip(4)?;
    }
    let colors = usize::from(r.u16()?);
    r.skip(4 * colors)?;
    Some(Description {
        name,
        device_type,
        led_count,
        zones,
        modes,
        active_mode,
    })
}

#[derive(Debug)]
pub enum RgbError {
    Unreachable,
    Protocol(String),
}

impl std::fmt::Display for RgbError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            RgbError::Unreachable => write!(f, "OpenRGB is not answering"),
            RgbError::Protocol(m) => write!(f, "OpenRGB sent something unexpected ({m})"),
        }
    }
}

/// Result of probing OpenRGB's handshake, controller count, and every controller's data.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProbeOutcome {
    /// Version, controller count, and all controller data packets answered within 3 s each.
    Healthy { device_count: u32 },
    /// Version and controller count answered, but a controller's data packet timed out.
    ControllerDataTimeout,
    /// TCP connection, handshake, or controller count failed.
    Unreachable,
}

enum ReadStepErr {
    Timeout,
    Io,
    Protocol(String),
}

impl From<ReadStepErr> for RgbError {
    fn from(e: ReadStepErr) -> Self {
        match e {
            ReadStepErr::Timeout | ReadStepErr::Io => RgbError::Unreachable,
            ReadStepErr::Protocol(m) => RgbError::Protocol(m),
        }
    }
}

impl OpenRgb {
    async fn connect_handshake_with_timeout(
        addr: std::net::SocketAddr,
        step_timeout: Duration,
    ) -> Result<(OpenRgb, u32), RgbError> {
        let stream = timeout(step_timeout, TcpStream::connect(addr))
            .await
            .map_err(|_| RgbError::Unreachable)?
            .map_err(|_| RgbError::Unreachable)?;
        let _ = stream.set_nodelay(true);
        let mut me = OpenRgb {
            stream,
            version: 0,
            device_list_stale: false,
            devices: Vec::new(),
        };
        me.send_with_timeout(0, ID_SET_CLIENT_NAME, b"Kynthos\0", step_timeout)
            .await?;
        me.send_with_timeout(
            0,
            ID_REQUEST_PROTOCOL_VERSION,
            &CLIENT_PROTOCOL.to_le_bytes(),
            step_timeout,
        )
        .await?;
        // Servers older than protocol 1 never answer this request.
        me.version = match me
            .expect_inner_with_timeout(ID_REQUEST_PROTOCOL_VERSION, false, step_timeout)
            .await
        {
            Ok(p) if p.len() >= 4 => {
                u32::from_le_bytes([p[0], p[1], p[2], p[3]]).min(CLIENT_PROTOCOL)
            }
            _ => 0,
        };
        me.send_with_timeout(0, ID_REQUEST_CONTROLLER_COUNT, &[], step_timeout)
            .await?;
        let count = me
            .expect_inner_with_timeout(ID_REQUEST_CONTROLLER_COUNT, false, step_timeout)
            .await?;
        let count = u32::from_le_bytes(
            count
                .get(..4)
                .and_then(|b| b.try_into().ok())
                .ok_or_else(|| RgbError::Protocol("device count".into()))?,
        );
        Ok((me, count))
    }

    pub async fn connect(addr: std::net::SocketAddr) -> Result<OpenRgb, RgbError> {
        let (mut me, count) = Self::connect_handshake_with_timeout(addr, IO_TIMEOUT).await?;
        for index in 0..count.min(64) {
            let device = me.load_device(index).await?;
            me.devices.push(device);
        }
        Ok(me)
    }

    /// Opens a fresh connection to `addr` and requests version, controller count, and each
    /// controller's data (3 s limit per answer).
    pub async fn probe_controllers(addr: std::net::SocketAddr) -> ProbeOutcome {
        Self::probe_controllers_with_timeout(addr, IO_TIMEOUT).await
    }

    /// Same as `probe_controllers`, with a caller-supplied per-answer timeout.
    pub async fn probe_controllers_with_timeout(
        addr: std::net::SocketAddr,
        step_timeout: Duration,
    ) -> ProbeOutcome {
        let Ok((mut me, count)) = Self::connect_handshake_with_timeout(addr, step_timeout).await
        else {
            return ProbeOutcome::Unreachable;
        };
        for index in 0..count.min(64) {
            let payload = if me.version == 0 {
                Vec::new()
            } else {
                me.version.to_le_bytes().to_vec()
            };
            if me
                .send_with_timeout(index, ID_REQUEST_CONTROLLER_DATA, &payload, step_timeout)
                .await
                .is_err()
            {
                return ProbeOutcome::Unreachable;
            }
            match me
                .expect_inner_with_timeout(ID_REQUEST_CONTROLLER_DATA, false, step_timeout)
                .await
            {
                Ok(_) => {}
                Err(ReadStepErr::Timeout) => return ProbeOutcome::ControllerDataTimeout,
                Err(ReadStepErr::Io | ReadStepErr::Protocol(_)) => {
                    return ProbeOutcome::Unreachable;
                }
            }
        }
        ProbeOutcome::Healthy {
            device_count: count,
        }
    }

    async fn load_device(&mut self, index: u32) -> Result<Device, RgbError> {
        // Protocol 0 servers take no data here; newer ones want the agreed version.
        let payload = if self.version == 0 {
            Vec::new()
        } else {
            self.version.to_le_bytes().to_vec()
        };
        self.send(index, ID_REQUEST_CONTROLLER_DATA, &payload)
            .await?;
        let blob = self.expect(ID_REQUEST_CONTROLLER_DATA).await?;
        Ok(match parse_description(&blob, self.version) {
            Some(d) => Device {
                index,
                name: d.name,
                device_type: d.device_type,
                led_count: d.led_count,
                zones: d.zones,
                modes: d.modes,
                active_mode: d.active_mode,
            },
            None => Device {
                index,
                name: format!("Device {index}"),
                device_type: u32::MAX,
                led_count: 0,
                zones: Vec::new(),
                modes: Vec::new(),
                active_mode: -1,
            },
        })
    }

    /// Gives every empty addressable header (fans, cooler) `leds` LEDs (kept within what the
    /// zone allows), because OpenRGB starts such headers at 0 and they would stay dark. Returns
    /// what was sized as `(device name, zone name, LEDs)` and reloads the changed devices.
    pub async fn size_empty_headers(
        &mut self,
        leds: u32,
    ) -> Result<Vec<(String, String, u32)>, RgbError> {
        let mut done = Vec::new();
        for pos in 0..self.devices.len() {
            let (index, name) = (self.devices[pos].index, self.devices[pos].name.clone());
            let zones = self.devices[pos].zones.clone();
            let mut changed = false;
            for (z, zone) in zones.iter().enumerate() {
                if !zone.is_empty_header() {
                    continue;
                }
                let size = leds.clamp(zone.leds_min.max(1), zone.leds_max);
                let mut payload = (z as u32).to_le_bytes().to_vec();
                payload.extend_from_slice(&size.to_le_bytes());
                self.send(index, ID_RESIZE_ZONE, &payload).await?;
                done.push((name.clone(), zone.name.clone(), size));
                changed = true;
            }
            if changed {
                self.devices[pos] = self.load_device(index).await?;
            }
        }
        Ok(done)
    }

    async fn send_with_timeout(
        &mut self,
        dev: u32,
        id: u32,
        payload: &[u8],
        step_timeout: Duration,
    ) -> Result<(), RgbError> {
        timeout(
            step_timeout,
            self.stream.write_all(&packet(dev, id, payload)),
        )
        .await
        .map_err(|_| RgbError::Unreachable)?
        .map_err(|_| RgbError::Unreachable)
    }

    async fn send(&mut self, dev: u32, id: u32, payload: &[u8]) -> Result<(), RgbError> {
        self.send_with_timeout(dev, id, payload, IO_TIMEOUT).await
    }

    /// Reads packets until one with `id` arrives (the server may push others, such as a changed
    /// device list) and returns its payload.
    async fn expect(&mut self, id: u32) -> Result<Vec<u8>, RgbError> {
        self.expect_inner(id, false).await
    }

    async fn expect_inner_with_timeout(
        &mut self,
        id: u32,
        track_device_updates: bool,
        step_timeout: Duration,
    ) -> Result<Vec<u8>, ReadStepErr> {
        for _ in 0..16 {
            let mut head = [0u8; HEADER_LEN];
            timeout(step_timeout, self.stream.read_exact(&mut head))
                .await
                .map_err(|_| ReadStepErr::Timeout)?
                .map_err(|_| ReadStepErr::Io)?;
            if &head[..4] != MAGIC {
                return Err(ReadStepErr::Protocol("not an OpenRGB packet".into()));
            }
            let got = u32::from_le_bytes([head[8], head[9], head[10], head[11]]);
            let size = u32::from_le_bytes([head[12], head[13], head[14], head[15]]);
            if size > MAX_PACKET {
                return Err(ReadStepErr::Protocol("packet too large".into()));
            }
            let mut body = vec![0u8; size as usize];
            timeout(step_timeout, self.stream.read_exact(&mut body))
                .await
                .map_err(|_| ReadStepErr::Timeout)?
                .map_err(|_| ReadStepErr::Io)?;
            if got == id {
                return Ok(body);
            }
            if track_device_updates && got == ID_DEVICE_LIST_UPDATED {
                self.device_list_stale = true;
            }
        }
        Err(ReadStepErr::Protocol("no answer".into()))
    }

    async fn expect_inner(
        &mut self,
        id: u32,
        track_device_updates: bool,
    ) -> Result<Vec<u8>, RgbError> {
        self.expect_inner_with_timeout(id, track_device_updates, IO_TIMEOUT)
            .await
            .map_err(Into::into)
    }

    /// Round-trips a lightweight controller-count request so preceding LED/mode writes have been
    /// read and processed by OpenRGB before the caller queues another frame.
    pub async fn sync(&mut self) -> Result<(), RgbError> {
        self.send(0, ID_REQUEST_CONTROLLER_COUNT, &[]).await?;
        let count = self.expect_inner(ID_REQUEST_CONTROLLER_COUNT, true).await?;
        if count.len() < 4 {
            return Err(RgbError::Protocol("device count".into()));
        }
        Ok(())
    }

    /// True when the server sent something unasked (it announces a changed device list) or the
    /// connection is gone: what this client knows about the devices is then out of date.
    pub fn needs_refresh(&mut self) -> bool {
        if self.device_list_stale {
            return true;
        }
        let mut buf = [0u8; 4096];
        match self.stream.try_read(&mut buf) {
            Ok(_) => true,
            Err(e) => e.kind() != std::io::ErrorKind::WouldBlock,
        }
    }

    /// The protocol version agreed with the server.
    pub fn version(&self) -> u32 {
        self.version
    }

    /// Switches a device to `mode` (its index in the device's mode list) with the values in
    /// `mode` (speed, brightness, colours). Nothing is written to the device's own memory.
    pub async fn update_mode(
        &mut self,
        device: u32,
        mode_index: u32,
        mode: &Mode,
    ) -> Result<(), RgbError> {
        let payload = update_mode_payload(mode_index, mode, self.version);
        self.send(device, ID_UPDATE_MODE, &payload).await
    }

    /// Like `update_mode`, but also asks the device to keep the mode across power loss. Flash
    /// wear is real on some controllers, so Kynthos does not use this on its own.
    pub async fn save_mode(
        &mut self,
        device: u32,
        mode_index: u32,
        mode: &Mode,
    ) -> Result<(), RgbError> {
        let payload = update_mode_payload(mode_index, mode, self.version);
        self.send(device, ID_SAVE_MODE, &payload).await
    }

    /// Paints every LED of one device the same colour (for modes that take their colour per LED).
    pub async fn set_device_color(&mut self, device: u32, rgb: [u8; 3]) -> Result<(), RgbError> {
        let Some(count) = self
            .devices
            .iter()
            .find(|d| d.index == device)
            .map(|d| d.led_count)
        else {
            return Ok(());
        };
        if count == 0 {
            return Ok(());
        }
        self.send(
            device,
            ID_UPDATE_LEDS,
            &update_leds_payload(&vec![rgb; count]),
        )
        .await
    }

    /// Puts one device in its direct (per LED) mode so colours sent next stay as sent.
    pub async fn set_device_direct_mode(&mut self, device: u32) -> Result<(), RgbError> {
        self.send(device, ID_SET_CUSTOM_MODE, &[]).await
    }

    /// Switches `device` to its `"Direct"` mode via `UPDATEMODE` when that mode is listed
    /// (so controllers where `"Direct"` is not mode 0 do not land on `"Static"`), and sets
    /// brightness to max so per-LED scaling is not applied twice. Falls back to
    /// `ID_SET_CUSTOM_MODE` when `"Direct"` is not in `device.modes`.
    pub async fn set_device_direct_mode_for(&mut self, device: &Device) -> Result<(), RgbError> {
        if let Some((idx, direct)) = device
            .modes
            .iter()
            .enumerate()
            .find(|(_, m)| m.name.eq_ignore_ascii_case("Direct"))
        {
            let mut mode = direct.clone();
            if mode.has_brightness() {
                mode.brightness = mode.brightness_max;
            }
            self.update_mode(device.index, idx as u32, &mode).await
        } else {
            self.set_device_direct_mode(device.index).await
        }
    }

    /// Sends per-LED colours for an entire device via `RGBCONTROLLER_UPDATELEDS`.
    pub async fn update_leds(&mut self, device: u32, colors: &[[u8; 3]]) -> Result<(), RgbError> {
        if colors.is_empty() {
            return Ok(());
        }
        self.send(device, ID_UPDATE_LEDS, &update_leds_payload(colors))
            .await
    }

    /// Sends per-LED colours for a single zone via `RGBCONTROLLER_UPDATEZONELEDS` (ID 1051).
    pub async fn update_zone_leds(
        &mut self,
        device: u32,
        zone_index: u32,
        colors: &[[u8; 3]],
    ) -> Result<(), RgbError> {
        if colors.is_empty() {
            return Ok(());
        }
        self.send(
            device,
            ID_UPDATE_ZONE_LEDS,
            &update_zone_leds_payload(zone_index, colors),
        )
        .await
    }

    /// Puts every device in its direct (per LED) mode so colours sent next stay as sent.
    pub async fn set_direct_mode(&mut self) -> Result<(), RgbError> {
        let indexes: Vec<u32> = self.devices.iter().map(|d| d.index).collect();
        for index in indexes {
            self.send(index, ID_SET_CUSTOM_MODE, &[]).await?;
        }
        Ok(())
    }

    /// Paints every LED of every device the same colour.
    pub async fn set_all(&mut self, rgb: [u8; 3]) -> Result<(), RgbError> {
        let frames: Vec<(u32, Vec<u8>)> = self
            .devices
            .iter()
            .filter(|d| d.led_count > 0)
            .map(|d| (d.index, update_leds_payload(&vec![rgb; d.led_count])))
            .collect();
        for (index, payload) in frames {
            self.send(index, ID_UPDATE_LEDS, &payload).await?;
        }
        Ok(())
    }

    pub fn led_total(&self) -> usize {
        self.devices.iter().map(|d| d.led_count).sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    fn string(s: &str) -> Vec<u8> {
        let mut v = ((s.len() + 1) as u16).to_le_bytes().to_vec();
        v.extend_from_slice(s.as_bytes());
        v.push(0);
        v
    }

    fn u32le(v: u32) -> Vec<u8> {
        v.to_le_bytes().to_vec()
    }

    fn mode(version: u32, name: &str, colors: usize) -> Vec<u8> {
        let mut b = string(name);
        if version < 6 {
            b.extend(u32le(1)); // mode value
        }
        let words = if version >= 3 { 11 } else { 8 };
        for i in 0..words {
            b.extend(u32le(100 + i)); // flags, speeds, brightness, colours, direction, colour mode
        }
        b.extend_from_slice(&(colors as u16).to_le_bytes());
        for _ in 0..colors {
            b.extend_from_slice(&[7, 7, 7, 0]);
        }
        b
    }

    fn zone(version: u32, name: &str, matrix: bool) -> Vec<u8> {
        let mut b = string(name);
        for v in [1, 1, 8, 4] {
            b.extend(u32le(v)); // type, leds min, max, count
        }
        if matrix {
            let len = 8 + 4 * 2u16;
            b.extend_from_slice(&len.to_le_bytes());
            b.extend(u32le(1)); // height
            b.extend(u32le(2)); // width
            b.extend(u32le(0));
            b.extend(u32le(1));
        } else {
            b.extend_from_slice(&0u16.to_le_bytes());
        }
        if version >= 4 {
            b.extend_from_slice(&1u16.to_le_bytes()); // one segment
            b.extend(string("seg"));
            for v in [0, 0, 2] {
                b.extend(u32le(v));
            }
        }
        if version >= 5 {
            b.extend(u32le(3)); // zone flags
        }
        b
    }

    /// A device description laid out as the protocol documents it, for protocol `version`
    /// (0 to 5): header, strings, modes, zones, LEDs, colours, then the version 5 tail.
    fn description(version: u32, name: &str, leds: usize) -> Vec<u8> {
        let mut b = vec![0u8; 4]; // data size, patched at the end
        b.extend(u32le(5)); // device type
        b.extend(string(name));
        if version >= 1 {
            b.extend(string("Vendor"));
        }
        for s in ["Desc", "1.0", "serial", "loc"] {
            b.extend(string(s));
        }
        b.extend_from_slice(&2u16.to_le_bytes()); // two modes
        b.extend(u32le(1)); // active mode
        b.extend(mode(version, "Direct", 0));
        b.extend(mode(version, "Rainbow", 2));
        b.extend_from_slice(&2u16.to_le_bytes()); // two zones
        b.extend(zone(version, "Z1", true));
        b.extend(zone(version, "Z2", false));
        b.extend_from_slice(&(leds as u16).to_le_bytes());
        for i in 0..leds {
            b.extend(string(&format!("LED {i}")));
            b.extend(u32le(i as u32)); // LED value, dropped in protocol 6
        }
        b.extend_from_slice(&(leds as u16).to_le_bytes());
        for _ in 0..leds {
            b.extend_from_slice(&[9, 9, 9, 0]);
        }
        if version >= 5 {
            // Alternative LED names and flags come after the colours.
            b.extend_from_slice(&3u16.to_le_bytes());
            for n in ["a", "b", "c"] {
                b.extend(string(n));
            }
            b.extend(u32le(0)); // controller flags
        }
        let size = b.len() as u32;
        b[..4].copy_from_slice(&size.to_le_bytes());
        b
    }

    async fn read_packet(s: &mut TcpStream) -> Option<(u32, u32, Vec<u8>)> {
        let mut head = [0u8; 16];
        s.read_exact(&mut head).await.ok()?;
        assert_eq!(&head[..4], b"ORGB");
        let dev = u32::from_le_bytes(head[4..8].try_into().unwrap());
        let id = u32::from_le_bytes(head[8..12].try_into().unwrap());
        let size = u32::from_le_bytes(head[12..16].try_into().unwrap()) as usize;
        let mut body = vec![0u8; size];
        s.read_exact(&mut body).await.ok()?;
        Some((dev, id, body))
    }

    /// A fake OpenRGB: two devices, records what the client sent, replies per the protocol.
    async fn fake_server(listener: TcpListener, speaks: u32) -> Vec<(u32, u32, Vec<u8>)> {
        let (mut s, _) = listener.accept().await.unwrap();
        let mut seen = Vec::new();
        while let Some((dev, id, body)) = read_packet(&mut s).await {
            seen.push((dev, id, body.clone()));
            match id {
                ID_REQUEST_PROTOCOL_VERSION => s
                    .write_all(&packet(0, id, &speaks.to_le_bytes()))
                    .await
                    .unwrap(),
                ID_REQUEST_CONTROLLER_COUNT => {
                    // A pushed "device list updated" packet comes first: the client must skip it.
                    s.write_all(&packet(0, 100, &[])).await.unwrap();
                    s.write_all(&packet(0, id, &2u32.to_le_bytes()))
                        .await
                        .unwrap()
                }
                ID_REQUEST_CONTROLLER_DATA => {
                    // The server describes the device in the version the client asked with.
                    let asked = if body.len() == 4 {
                        u32::from_le_bytes(body[..4].try_into().unwrap())
                    } else {
                        0
                    };
                    let d = if dev == 0 {
                        description(asked, "Gigabyte Fusion 2", 12)
                    } else {
                        description(asked, "RAM stick", 5)
                    };
                    s.write_all(&packet(dev, id, &d)).await.unwrap()
                }
                ID_UPDATE_LEDS if dev == 1 => break,
                _ => {}
            }
        }
        seen
    }

    #[tokio::test]
    async fn the_client_lists_devices_and_paints_every_led() {
        // A newer server (protocol 6) is asked to speak 5; an older one is followed down.
        for (server_speaks, agreed) in [(6, 5), (5, 5), (3, 3), (1, 1)] {
            check_session(server_speaks, agreed).await;
        }
    }

    /// A stuck board: the server says it has a device, then never sends its data.
    #[tokio::test]
    async fn a_probe_tells_a_silent_board_from_a_dead_server() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            loop {
                let mut head = [0u8; 16];
                if s.read_exact(&mut head).await.is_err() {
                    break;
                }
                let id = u32::from_le_bytes(head[8..12].try_into().unwrap());
                let len = u32::from_le_bytes(head[12..16].try_into().unwrap());
                let mut body = vec![0u8; len as usize];
                s.read_exact(&mut body).await.unwrap();
                let answer: u32 = match id {
                    ID_REQUEST_PROTOCOL_VERSION => 5,
                    ID_REQUEST_CONTROLLER_COUNT => 1,
                    _ => continue,
                };
                s.write_all(&packet(0, id, &answer.to_le_bytes()))
                    .await
                    .unwrap();
            }
        });
        let short = Duration::from_millis(300);
        assert_eq!(
            OpenRgb::probe_controllers_with_timeout(addr, short).await,
            ProbeOutcome::ControllerDataTimeout
        );
        server.await.unwrap();
        assert_eq!(
            OpenRgb::probe_controllers_with_timeout(addr, short).await,
            ProbeOutcome::Unreachable
        );
    }

    async fn check_session(server_speaks: u32, agreed: u32) {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(fake_server(listener, server_speaks));

        let mut rgb = OpenRgb::connect(addr).await.unwrap();
        let seen_devices: Vec<(u32, &str, usize)> = rgb
            .devices
            .iter()
            .map(|d| (d.index, d.name.as_str(), d.led_count))
            .collect();
        assert_eq!(
            seen_devices,
            vec![(0, "Gigabyte Fusion 2", 12), (1, "RAM stick", 5)]
        );
        assert_eq!(rgb.led_total(), 17);
        rgb.set_direct_mode().await.unwrap();
        rgb.set_all([255, 128, 0]).await.unwrap();

        let seen = server.await.unwrap();
        // It introduced itself, asked for the version the client speaks, and asked each device.
        assert_eq!(seen[0].1, ID_SET_CLIENT_NAME);
        assert_eq!(seen[1].1, ID_REQUEST_PROTOCOL_VERSION);
        assert_eq!(seen[1].2, CLIENT_PROTOCOL.to_le_bytes());
        let data_requests: Vec<_> = seen
            .iter()
            .filter(|p| p.1 == ID_REQUEST_CONTROLLER_DATA)
            .collect();
        assert_eq!(data_requests.len(), 2);
        // The negotiated version, the lower of both, is what it asks devices with.
        assert_eq!(data_requests[0].2, agreed.to_le_bytes());
        assert_eq!(seen.iter().filter(|p| p.1 == ID_SET_CUSTOM_MODE).count(), 2);
        let leds: Vec<_> = seen.iter().filter(|p| p.1 == ID_UPDATE_LEDS).collect();
        assert_eq!(leds.len(), 2);
        assert_eq!(leds[0].0, 0);
        assert_eq!(leds[0].2, update_leds_payload(&[[255, 128, 0]; 12]));
        assert_eq!(leds[1].2.len(), 4 + 2 + 5 * 4);
    }

    #[tokio::test]
    async fn nothing_listening_is_reported_as_unreachable() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        drop(listener);
        assert!(matches!(
            OpenRgb::connect(addr).await,
            Err(RgbError::Unreachable)
        ));
    }

    #[test]
    fn packets_and_led_payloads_have_the_documented_shape() {
        let p = packet(2, 1050, &[1, 2, 3]);
        assert_eq!(&p[..4], b"ORGB");
        assert_eq!(&p[4..8], 2u32.to_le_bytes());
        assert_eq!(&p[8..12], 1050u32.to_le_bytes());
        assert_eq!(&p[12..16], 3u32.to_le_bytes());
        let leds = update_leds_payload(&[[1, 2, 3], [4, 5, 6]]);
        assert_eq!(leds, vec![14, 0, 0, 0, 2, 0, 1, 2, 3, 0, 4, 5, 6, 0]);
    }

    #[test]
    fn descriptions_parse_in_every_protocol_version() {
        for version in 0..=5 {
            let d = parse_description(&description(version, "Board", 7), version)
                .unwrap_or_else(|| panic!("protocol {version}"));
            assert_eq!(d.name, "Board");
            assert_eq!(d.led_count, 7);
            assert_eq!(d.zones.len(), 2);
        }
        // A cut-off description is refused rather than guessed at.
        let blob = description(5, "Board", 7);
        assert_eq!(parse_description(&blob[..blob.len() - 30], 5), None);
        assert_eq!(parse_description(&[1, 2, 3], 5), None);
    }

    #[test]
    fn modes_parse_fully_and_encode_back_to_the_same_bytes() {
        for version in [0, 1, 3, 5] {
            let d = parse_description(&description(version, "Board", 4), version).unwrap();
            assert_eq!(d.device_type, 5);
            assert_eq!(d.active_mode, 1);
            assert_eq!(d.modes.len(), 2);
            let m = &d.modes[1];
            assert_eq!(m.name, "Rainbow");
            assert_eq!(
                (m.value, m.flags, m.speed_min, m.speed_max),
                (1, 100, 101, 102)
            );
            assert_eq!(m.colors, vec![[7, 7, 7]; 2]);
            if version >= 3 {
                assert_eq!((m.brightness_min, m.brightness_max), (103, 104));
                assert_eq!((m.colors_min, m.colors_max, m.speed), (105, 106, 107));
                assert_eq!((m.brightness, m.direction, m.color_mode), (108, 109, 110));
            } else {
                assert_eq!((m.colors_min, m.colors_max, m.speed), (103, 104, 105));
                assert_eq!((m.direction, m.color_mode), (106, 107));
            }
            assert_eq!(
                m.encode(version),
                mode(version, "Rainbow", 2),
                "protocol {version}"
            );
        }
    }

    #[test]
    fn update_mode_packets_carry_size_index_and_the_mode() {
        let m = Mode {
            name: "Static".into(),
            value: 1,
            flags: FLAG_HAS_BRIGHTNESS,
            brightness: 7,
            color_mode: COLORS_MODE_SPECIFIC,
            colors: vec![[1, 2, 3]],
            ..Default::default()
        };
        assert!(m.has_brightness() && !m.has_speed());
        let p = update_mode_payload(3, &m, 5);
        assert_eq!(
            u32::from_le_bytes(p[..4].try_into().unwrap()) as usize,
            p.len()
        );
        assert_eq!(u32::from_le_bytes(p[4..8].try_into().unwrap()), 3);
        assert_eq!(&p[8..], m.encode(5).as_slice());
        // Protocol 6 has no mode value on the wire.
        assert_eq!(m.encode(5).len(), m.encode(6).len() + 4);
    }

    #[test]
    fn protocol_zero_asks_for_data_without_a_version() {
        // Version 0 has no vendor string and short modes; the parser must still find the LEDs.
        let d = parse_description(&description(0, "Old", 3), 0).unwrap();
        assert_eq!((d.name.as_str(), d.led_count), ("Old", 3));
    }

    /// Needs a real OpenRGB server on 127.0.0.1:6742: `cargo test live_ -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore]
    async fn live_server_lists_devices_with_leds() {
        let addr = std::net::SocketAddr::from(([127, 0, 0, 1], SDK_PORT));
        let mut rgb = OpenRgb::connect(addr)
            .await
            .expect("OpenRGB must be running");
        eprintln!("version {} devices {:?}", rgb.version, rgb.devices);
        assert!(rgb.led_total() > 0, "no LEDs parsed: {:?}", rgb.devices);
        rgb.set_direct_mode().await.unwrap();
        rgb.set_all([0, 0, 255]).await.unwrap();
    }

    /// A server that is still detecting hardware lists no devices, then announces a change: the
    /// client sees an empty list and learns that its picture is out of date.
    #[tokio::test]
    async fn an_empty_list_and_a_pushed_update_mark_the_client_stale() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            loop {
                let Some((_, id, _)) = read_packet(&mut s).await else {
                    return;
                };
                match id {
                    ID_REQUEST_PROTOCOL_VERSION => {
                        s.write_all(&packet(0, id, &5u32.to_le_bytes()))
                            .await
                            .unwrap();
                    }
                    ID_REQUEST_CONTROLLER_COUNT => {
                        s.write_all(&packet(0, id, &0u32.to_le_bytes()))
                            .await
                            .unwrap();
                        tokio::time::sleep(Duration::from_millis(200)).await;
                        // NET_PACKET_ID_DEVICE_LIST_UPDATED
                        s.write_all(&packet(0, 100, &[])).await.unwrap();
                        tokio::time::sleep(Duration::from_millis(500)).await;
                        return;
                    }
                    _ => {}
                }
            }
        });
        let mut rgb = OpenRgb::connect(addr).await.unwrap();
        assert_eq!(rgb.led_total(), 0);
        assert!(!rgb.needs_refresh(), "nothing was pushed yet");
        tokio::time::sleep(Duration::from_millis(400)).await;
        assert!(rgb.needs_refresh(), "the pushed update was not noticed");
        server.await.unwrap();
    }

    #[test]
    fn only_resizable_empty_linear_zones_count_as_dark_headers() {
        let z = |kind, min, max, count| Zone {
            name: "z".into(),
            kind,
            leds_min: min,
            leds_max: max,
            leds_count: count,
        };
        assert!(z(1, 0, 256, 0).is_empty_header());
        assert!(!z(1, 0, 256, 12).is_empty_header(), "already sized");
        assert!(!z(1, 12, 12, 12).is_empty_header(), "fixed strip");
        assert!(!z(0, 1, 1, 1).is_empty_header(), "single LED");
    }

    #[test]
    fn zone_led_payloads_and_offsets_match_protocol() {
        let p = update_zone_leds_payload(2, &[[10, 20, 30], [40, 50, 60]]);
        assert_eq!(
            p,
            vec![18, 0, 0, 0, 2, 0, 0, 0, 2, 0, 10, 20, 30, 0, 40, 50, 60, 0]
        );
        let dev = Device {
            index: 0,
            name: "Board".into(),
            device_type: DEVICE_TYPE_MOTHERBOARD,
            led_count: 40,
            zones: vec![
                Zone {
                    name: "Onboard".into(),
                    kind: 0,
                    leds_min: 4,
                    leds_max: 4,
                    leds_count: 4,
                },
                Zone {
                    name: "ARGB_V2_1".into(),
                    kind: ZONE_LINEAR,
                    leds_min: 0,
                    leds_max: 256,
                    leds_count: 36,
                },
            ],
            modes: vec![],
            active_mode: 0,
        };
        assert_eq!(zone_led_offsets(&dev), vec![(0, 0, 4), (1, 4, 36)]);

        let no_zones = Device {
            index: 1,
            name: "Strip".into(),
            device_type: 5,
            led_count: 10,
            zones: vec![],
            modes: vec![],
            active_mode: 0,
        };
        assert_eq!(zone_led_offsets(&no_zones), vec![(0, 0, 10)]);
    }

    #[tokio::test]
    async fn sync_round_trip_follows_led_updates_and_notices_pushed_device_list_change() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut saw_zone_update = false;
            while let Some((_, id, _)) = read_packet(&mut s).await {
                match id {
                    ID_REQUEST_PROTOCOL_VERSION => {
                        s.write_all(&packet(0, id, &5u32.to_le_bytes()))
                            .await
                            .unwrap();
                    }
                    ID_REQUEST_CONTROLLER_COUNT => {
                        if saw_zone_update {
                            // Notify of device change before replying to sync.
                            s.write_all(&packet(0, 100, &[])).await.unwrap();
                        }
                        s.write_all(&packet(0, id, &0u32.to_le_bytes()))
                            .await
                            .unwrap();
                        if saw_zone_update {
                            break;
                        }
                    }
                    ID_UPDATE_ZONE_LEDS => {
                        saw_zone_update = true;
                    }
                    _ => {}
                }
            }
            saw_zone_update
        });

        let mut rgb = OpenRgb::connect(addr).await.unwrap();
        assert!(!rgb.needs_refresh());
        rgb.update_zone_leds(0, 1, &[[10, 20, 30]]).await.unwrap();
        rgb.sync().await.unwrap();
        assert!(rgb.needs_refresh());
        assert!(server.await.unwrap());
    }
}
