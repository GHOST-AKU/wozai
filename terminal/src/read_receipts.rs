//! Optional NIM4 read receipts. Both peers must negotiate and enable them.
use crate::wire::{Decoder, Frame, PONG};
use anyhow::{Result, ensure};
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use uuid::Uuid;

pub const KIND: u8 = 20;
pub const MAX_IDS: usize = 32;
pub const MAX_BYTES: usize = 19 + 16 * MAX_IDS;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Body {
    Policy(bool),
    Read(Vec<Uuid>),
    Acknowledged(Vec<Uuid>),
}

#[derive(Debug, PartialEq, Eq)]
pub struct Packet {
    pub epoch: u64,
    pub peer_epoch: u64,
    pub body: Body,
}

impl Packet {
    pub fn decode(bytes: &[u8]) -> Result<Self> {
        ensure!(
            (19..=MAX_BYTES).contains(&bytes.len()),
            "invalid read receipt size"
        );
        let mut input = Decoder::new(bytes);
        ensure!(input.byte()? == 1, "invalid read receipt version");
        let kind = input.byte()?;
        let epoch = input.long()?;
        let peer_epoch = input.long()?;
        let count = usize::from(input.byte()?);
        ensure!(epoch > 0, "invalid read receipt epoch");
        let body = if kind == 0 {
            ensure!(peer_epoch == 0 && count <= 1, "invalid read receipt policy");
            Body::Policy(count == 1)
        } else {
            ensure!(
                matches!(kind, 1 | 2) && peer_epoch > 0 && (1..=MAX_IDS).contains(&count),
                "invalid read receipt batch"
            );
            let mut ids = Vec::with_capacity(count);
            for _ in 0..count {
                let id = Uuid::from_slice(&input.bytes(16)?)?;
                ensure!(!ids.contains(&id), "duplicate read receipt ID");
                ids.push(id);
            }
            if kind == 1 {
                Body::Read(ids)
            } else {
                Body::Acknowledged(ids)
            }
        };
        input.done()?;
        Ok(Self {
            epoch,
            peer_epoch,
            body,
        })
    }

    fn frame(&self) -> Frame {
        let (kind, count, ids) = match &self.body {
            Body::Policy(enabled) => (0, u8::from(*enabled), &[][..]),
            Body::Read(ids) => (1, ids.len() as u8, ids.as_slice()),
            Body::Acknowledged(ids) => (2, ids.len() as u8, ids.as_slice()),
        };
        let mut frame = Frame::control(KIND);
        frame.data.extend([1, kind]);
        frame.data.extend(self.epoch.to_be_bytes());
        frame.data.extend(self.peer_epoch.to_be_bytes());
        frame.data.push(count);
        for id in ids {
            frame.data.extend(id.as_bytes());
        }
        frame
    }
}

pub struct Policy {
    request: u64,
    response: u64,
    replied: bool,
    negotiated: bool,
    enabled: bool,
    epoch: u64,
    peer_epoch: u64,
    peer_enabled: bool,
    outstanding: HashSet<Uuid>,
}
impl Policy {
    pub fn new(generation: &str, enabled: bool) -> Self {
        let token = |kind: &str, prefix: u64| {
            Sha256::digest(format!("wozai-read-receipt-v1\0{kind}\0{generation}").as_bytes())[..6]
                .iter()
                .fold(prefix, |value, byte| (value << 8) | u64::from(*byte))
        };
        Self {
            request: token("request", 0x5251),
            response: token("response", 0x5253),
            replied: false,
            negotiated: false,
            enabled,
            epoch: 1,
            peer_epoch: 0,
            peer_enabled: false,
            outstanding: HashSet::new(),
        }
    }
    fn probe(time: u64) -> Frame {
        let mut frame = Frame::control(PONG);
        frame.time = time;
        frame
    }
    pub fn start(&self) -> Frame {
        Self::probe(self.request)
    }
    pub fn receive_pong(&mut self, time: u64) -> Option<Frame> {
        if time == self.request && !self.replied {
            self.replied = true;
            return Some(Self::probe(self.response));
        }
        if time == self.response && !self.negotiated {
            self.negotiated = true;
            return Some(self.policy_frame());
        }
        None
    }
    fn policy_frame(&self) -> Frame {
        Packet {
            epoch: self.epoch,
            peer_epoch: 0,
            body: Body::Policy(self.enabled),
        }
        .frame()
    }
    pub fn set_enabled(&mut self, enabled: bool) -> Option<Frame> {
        if enabled == self.enabled {
            return None;
        }
        self.enabled = enabled;
        self.epoch += 1;
        self.outstanding.clear();
        self.negotiated.then(|| self.policy_frame())
    }
    pub fn active(&self) -> bool {
        self.negotiated && self.enabled && self.peer_enabled
    }
    pub fn receive(&mut self, packet: Packet) -> Result<Option<Body>> {
        ensure!(self.replied, "unnegotiated read receipt");
        if let Body::Policy(enabled) = packet.body {
            if packet.epoch > self.peer_epoch {
                self.peer_epoch = packet.epoch;
                self.peer_enabled = enabled;
                self.outstanding.clear();
            } else if packet.epoch == self.peer_epoch {
                ensure!(
                    enabled == self.peer_enabled,
                    "conflicting read receipt policy"
                );
            }
            return Ok(None);
        }
        if !self.active() || self.epoch != packet.peer_epoch || self.peer_epoch != packet.epoch {
            return Ok(None);
        }
        if let Body::Acknowledged(ids) = &packet.body {
            if ids.len() != self.outstanding.len()
                || !ids.iter().all(|id| self.outstanding.contains(id))
            {
                return Ok(None);
            }
            self.outstanding.clear();
        }
        Ok(Some(packet.body))
    }
    pub fn send(&mut self, ids: Vec<Uuid>) -> Option<Frame> {
        if !self.active() || !self.outstanding.is_empty() || ids.is_empty() {
            return None;
        }
        self.outstanding.extend(&ids);
        Some(self.frame(Body::Read(ids)))
    }
    pub fn ack(&self, ids: Vec<Uuid>) -> Frame {
        self.frame(Body::Acknowledged(ids))
    }
    fn frame(&self, body: Body) -> Frame {
        Packet {
            epoch: self.epoch,
            peer_epoch: self.peer_epoch,
            body,
        }
        .frame()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn negotiate(a: &mut Policy, b: &mut Policy) {
        let reply_to_a = b.receive_pong(a.start().time).unwrap();
        let reply_to_b = a.receive_pong(b.start().time).unwrap();
        let a_policy = a.receive_pong(reply_to_a.time).unwrap();
        let b_policy = b.receive_pong(reply_to_b.time).unwrap();
        a.receive(Packet::decode(&b_policy.data).unwrap()).unwrap();
        b.receive(Packet::decode(&a_policy.data).unwrap()).unwrap();
    }

    #[test]
    fn read_reports_require_reciprocal_policy_and_current_epochs() {
        let mut a = Policy::new(&"a".repeat(64), true);
        let mut b = Policy::new(&"a".repeat(64), true);
        let ids = vec![Uuid::from_u128(7)];
        assert!(a.send(ids.clone()).is_none());
        let other_session = Policy::new(&"b".repeat(64), true);
        assert!(a.receive_pong(other_session.start().time).is_none());
        negotiate(&mut a, &mut b);
        let read = a.send(ids.clone()).unwrap();
        assert!(a.send(ids.clone()).is_none());
        assert_eq!(
            b.receive(Packet::decode(&read.data).unwrap()).unwrap(),
            Some(Body::Read(ids.clone()))
        );
        let ack = b.ack(ids.clone());
        assert_eq!(
            a.receive(Packet::decode(&ack.data).unwrap()).unwrap(),
            Some(Body::Acknowledged(ids.clone()))
        );
        let revoked = b.set_enabled(false).unwrap();
        a.receive(Packet::decode(&revoked.data).unwrap()).unwrap();
        assert!(a.send(ids).is_none());
        assert!(
            b.receive(Packet::decode(&read.data).unwrap())
                .unwrap()
                .is_none()
        );
    }
}
