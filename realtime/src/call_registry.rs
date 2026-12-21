use crate::protocol::{CallClientEnvelope, CallKind};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use uuid::Uuid;

const CALL_MAX_ENTRIES: usize = 4096;
const SEEN_EVENT_TTL: Duration = Duration::from_secs(10 * 60);
pub const CALL_MAX_SEEN_EVENTS: usize = 524_288;
const MIN_HEARTBEAT_INTERVAL_MILLIS: u64 = 10_000;
const TERMINATION_ACK_TTL_MILLIS: u64 = 30_000;
pub const DEFAULT_CALL_INVITATION_TTL_SECONDS: u64 = 30;
pub const DEFAULT_CALL_ACTIVE_LEASE_SECONDS: u64 = 120;
pub const DEFAULT_CALL_RECOVERY_GRACE_SECONDS: u64 = 30;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CallState {
    Ringing,
    Connecting,
    Connected,
    Reconnecting,
    Ended,
    Rejected,
    Cancelled,
    Timeout,
    Busy,
    Failed,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum InvitationState {
    Pending,
    Accepted,
    Rejected,
    Busy,
}

#[derive(Clone, Debug, PartialEq)]
struct ActiveCall {
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    invitation_event_id: Uuid,
    invitation_created_at: u64,
    invited_devices: HashMap<Uuid, InvitationState>,
    accepted_device_id: Option<Uuid>,
    kind: CallKind,
    state: CallState,
    pending_termination_acknowledgements: HashSet<Uuid>,
    termination_ack_expires_at: Option<u64>,
    invitation_expires_at: u64,
    active_lease_expires_at: Option<u64>,
    disconnected_participants: HashMap<(Uuid, Uuid), u64>,
    last_heartbeat_at: HashMap<(Uuid, Uuid), u64>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CallError {
    CallNotFound,
    InvalidParticipant,
    InvalidState,
    CallAlreadyAccepted,
    DuplicateEvent,
    CapacityExceeded,
    RateLimited,
}

#[derive(Clone, Debug, PartialEq)]
pub enum CallOutcome {
    Invited {
        recipient_devices: Vec<Uuid>,
        created_at: u64,
        expires_at: u64,
    },
    Ringing {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    Accepted {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        cancelled_devices: Vec<Uuid>,
    },
    Rejected {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    RejectedPending,
    Busy {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    BusyPending,
    Relayed {
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        payload: Option<Value>,
    },
    Heartbeat,
    Connected {
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    },
    Ended {
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    },
    Cancelled {
        recipient_identity_id: Uuid,
        recipient_devices: Vec<Uuid>,
    },
    TerminationAcknowledged {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    TerminationAckPending,
    TimedOut {
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Option<Uuid>,
    },
    Failed,
}

#[derive(Clone, Debug)]
pub struct ExpiredCall {
    pub call_id: Uuid,
    pub kind: CallKind,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub recipient_identity_id: Uuid,
    pub invited_devices: Vec<Uuid>,
    pub accepted_device_id: Option<Uuid>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PendingCallInvitation {
    pub call_id: Uuid,
    pub event_id: Uuid,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub recipient_identity_id: Uuid,
    pub recipient_device_id: Uuid,
    pub kind: CallKind,
    pub created_at: u64,
    pub expires_at: u64,
}

#[derive(Default)]
struct CallRegistryInner {
    calls: HashMap<Uuid, ActiveCall>,
    seen_events: HashMap<Uuid, Instant>,
}

pub struct CallRegistry {
    inner: Mutex<CallRegistryInner>,
    invitation_ttl_millis: u64,
    active_lease_millis: u64,
    recovery_grace_millis: u64,
}

impl Default for CallRegistry {
    fn default() -> Self {
        Self::new(
            DEFAULT_CALL_INVITATION_TTL_SECONDS,
            DEFAULT_CALL_ACTIVE_LEASE_SECONDS,
            DEFAULT_CALL_RECOVERY_GRACE_SECONDS,
        )
    }
}

impl CallRegistry {
    pub fn new(
        invitation_ttl_seconds: u64,
        active_lease_seconds: u64,
        recovery_grace_seconds: u64,
    ) -> Self {
        assert!(invitation_ttl_seconds > 0);
        assert!(active_lease_seconds > 0);
        assert!(recovery_grace_seconds > 0);
        Self {
            inner: Mutex::new(CallRegistryInner::default()),
            invitation_ttl_millis: invitation_ttl_seconds.saturating_mul(1000),
            active_lease_millis: active_lease_seconds.saturating_mul(1000),
            recovery_grace_millis: recovery_grace_seconds.saturating_mul(1000),
        }
    }

    pub fn invite(
        &self,
        envelope: &CallClientEnvelope,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_devices: Vec<Uuid>,
    ) -> Result<CallOutcome, CallError> {
        self.invite_at(
            envelope,
            sender_identity_id,
            sender_device_id,
            recipient_devices,
            crate::connection::now_millis(),
        )
    }

    fn invite_at(
        &self,
        envelope: &CallClientEnvelope,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_devices: Vec<Uuid>,
        now_millis: u64,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        if inner.calls.len() >= CALL_MAX_ENTRIES {
            return Err(CallError::CapacityExceeded);
        }
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        if envelope.recipient_identity_id == sender_identity_id
            || recipient_devices.is_empty()
            || envelope.protocol_version != crate::protocol::CALL_PROTOCOL_VERSION
        {
            return Err(CallError::InvalidParticipant);
        }
        if inner.calls.contains_key(&envelope.call_id) {
            return Err(CallError::InvalidState);
        }

        let mut invited_devices = HashMap::new();
        for device_id in &recipient_devices {
            invited_devices.insert(*device_id, InvitationState::Pending);
        }
        inner.calls.insert(
            envelope.call_id,
            ActiveCall {
                sender_identity_id,
                sender_device_id,
                recipient_identity_id: envelope.recipient_identity_id,
                invitation_event_id: envelope.event_id,
                invitation_created_at: now_millis,
                invited_devices,
                accepted_device_id: None,
                kind: envelope.kind,
                state: CallState::Ringing,
                pending_termination_acknowledgements: HashSet::new(),
                termination_ack_expires_at: None,
                invitation_expires_at: now_millis.saturating_add(self.invitation_ttl_millis),
                active_lease_expires_at: None,
                disconnected_participants: HashMap::new(),
                last_heartbeat_at: HashMap::new(),
            },
        );
        let expires_at = now_millis.saturating_add(self.invitation_ttl_millis);
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Invited {
            recipient_devices,
            created_at: now_millis,
            expires_at,
        })
    }

    pub fn ringing(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.recipient_identity_id != identity_id
            || !call.invited_devices.contains_key(&device_id)
        {
            return Err(CallError::InvalidParticipant);
        }
        if call.state != CallState::Ringing
            || call.kind != envelope.kind
            || call.invited_devices.get(&device_id) != Some(&InvitationState::Pending)
        {
            return Err(CallError::InvalidState);
        }
        let sender_identity_id = call.sender_identity_id;
        let sender_device_id = call.sender_device_id;
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Ringing {
            sender_identity_id,
            sender_device_id,
        })
    }

    pub fn accept(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        self.accept_at(
            envelope,
            identity_id,
            device_id,
            crate::connection::now_millis(),
        )
    }

    fn accept_at(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.recipient_identity_id != identity_id
            || !call.invited_devices.contains_key(&device_id)
        {
            return Err(CallError::InvalidParticipant);
        }
        if call.kind != envelope.kind {
            return Err(CallError::InvalidState);
        }
        if call.accepted_device_id.is_some() {
            return Err(CallError::CallAlreadyAccepted);
        }
        if call.state != CallState::Ringing {
            return Err(CallError::InvalidState);
        }
        if call.invited_devices.get(&device_id) != Some(&InvitationState::Pending) {
            return Err(CallError::InvalidState);
        }

        call.accepted_device_id = Some(device_id);
        let sender_identity_id = call.sender_identity_id;
        let sender_device_id = call.sender_device_id;
        let recipient_identity_id = call.recipient_identity_id;
        call.state = if call.disconnected_participants.is_empty() {
            CallState::Connecting
        } else {
            CallState::Reconnecting
        };
        call.active_lease_expires_at = Some(now_millis.saturating_add(self.active_lease_millis));
        if let Some(invitation) = call.invited_devices.get_mut(&device_id) {
            *invitation = InvitationState::Accepted;
        }
        let cancelled_devices = call
            .invited_devices
            .iter_mut()
            .filter_map(|(other_device_id, state)| {
                if *other_device_id != device_id && *state == InvitationState::Pending {
                    *state = InvitationState::Rejected;
                    Some(*other_device_id)
                } else {
                    None
                }
            })
            .collect();
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Accepted {
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id: device_id,
            cancelled_devices,
        })
    }

    fn respond(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        terminal_state: InvitationState,
        call_state: CallState,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.recipient_identity_id != identity_id
            || !call.invited_devices.contains_key(&device_id)
        {
            return Err(CallError::InvalidParticipant);
        }
        if call.state != CallState::Ringing || call.kind != envelope.kind {
            return Err(CallError::InvalidState);
        }
        if call.invited_devices.get(&device_id) != Some(&InvitationState::Pending) {
            return Err(CallError::InvalidState);
        }
        let sender_identity_id = call.sender_identity_id;
        let sender_device_id = call.sender_device_id;
        call.invited_devices.insert(device_id, terminal_state);
        let terminal_outcome = {
            let all_terminal = call.invited_devices.values().all(|state| {
                *state != InvitationState::Pending && *state != InvitationState::Accepted
            });
            if all_terminal {
                let has_busy = call
                    .invited_devices
                    .values()
                    .any(|state| *state == InvitationState::Busy);
                Some(if has_busy {
                    CallOutcome::Busy {
                        sender_identity_id,
                        sender_device_id,
                    }
                } else {
                    CallOutcome::Rejected {
                        sender_identity_id,
                        sender_device_id,
                    }
                })
            } else {
                None
            }
        };
        if let Some(outcome) = terminal_outcome {
            inner.calls.remove(&envelope.call_id);
            Self::record_event(&mut inner, envelope.event_id);
            return Ok(outcome);
        }
        Self::record_event(&mut inner, envelope.event_id);
        Ok(if call_state == CallState::Busy {
            CallOutcome::BusyPending
        } else {
            CallOutcome::RejectedPending
        })
    }

    pub fn reject(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        self.respond(
            envelope,
            identity_id,
            device_id,
            InvitationState::Rejected,
            CallState::Rejected,
        )
    }

    pub fn busy(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        self.respond(
            envelope,
            identity_id,
            device_id,
            InvitationState::Busy,
            CallState::Busy,
        )
    }

    pub fn relay(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        payload: Option<Value>,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.state != CallState::Connecting
            && call.state != CallState::Connected
            && call.state != CallState::Reconnecting
        {
            return Err(CallError::InvalidState);
        }
        if call.kind != envelope.kind {
            return Err(CallError::InvalidState);
        }
        let target = if identity_id == call.sender_identity_id && device_id == call.sender_device_id
        {
            match call.accepted_device_id {
                Some(recipient_device_id) => {
                    Some((call.recipient_identity_id, recipient_device_id))
                }
                None => None,
            }
        } else if identity_id == call.recipient_identity_id
            && call.accepted_device_id == Some(device_id)
        {
            Some((call.sender_identity_id, call.sender_device_id))
        } else {
            None
        };
        let Some((recipient_identity_id, recipient_device_id)) = target else {
            return Err(CallError::InvalidParticipant);
        };
        call.active_lease_expires_at =
            Some(crate::connection::now_millis().saturating_add(self.active_lease_millis));
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Relayed {
            recipient_identity_id,
            recipient_device_id,
            payload,
        })
    }

    pub fn heartbeat(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if !matches!(
            call.state,
            CallState::Connecting | CallState::Connected | CallState::Reconnecting
        ) || call.kind != envelope.kind
        {
            return Err(CallError::InvalidState);
        }
        let participant = (identity_id, device_id);
        let is_sender =
            call.sender_identity_id == identity_id && call.sender_device_id == device_id;
        let is_accepted_recipient =
            call.recipient_identity_id == identity_id && call.accepted_device_id == Some(device_id);
        if !is_sender && !is_accepted_recipient {
            return Err(CallError::InvalidParticipant);
        }
        if call.disconnected_participants.contains_key(&participant)
            || call
                .disconnected_participants
                .values()
                .any(|deadline| *deadline <= now_millis)
        {
            return Err(CallError::InvalidState);
        }
        if call
            .last_heartbeat_at
            .get(&participant)
            .is_some_and(|last| now_millis.saturating_sub(*last) < MIN_HEARTBEAT_INTERVAL_MILLIS)
        {
            return Err(CallError::RateLimited);
        }
        call.last_heartbeat_at.insert(participant, now_millis);
        call.active_lease_expires_at = Some(now_millis.saturating_add(self.active_lease_millis));
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Heartbeat)
    }

    pub fn connected(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if !matches!(
            call.state,
            CallState::Connecting | CallState::Connected | CallState::Reconnecting
        ) || call.kind != envelope.kind
        {
            return Err(CallError::InvalidState);
        }
        let sender = call.sender_identity_id == identity_id && call.sender_device_id == device_id;
        let accepted_recipient =
            call.recipient_identity_id == identity_id && call.accepted_device_id == Some(device_id);
        if !sender && !accepted_recipient {
            return Err(CallError::InvalidParticipant);
        }
        if call.disconnected_participants.is_empty() {
            call.state = CallState::Connected;
        } else {
            call.state = CallState::Reconnecting;
        }
        call.active_lease_expires_at = Some(now_millis.saturating_add(self.active_lease_millis));
        let (recipient_identity_id, recipient_device_id) = if sender {
            (
                call.recipient_identity_id,
                call.accepted_device_id
                    .expect("connected call has an accepted device"),
            )
        } else {
            (call.sender_identity_id, call.sender_device_id)
        };
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Connected {
            recipient_identity_id,
            recipient_device_id,
        })
    }

    pub fn end(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        let accepted_sender =
            call.accepted_device_id == Some(device_id) && call.recipient_identity_id == identity_id;
        let original_sender =
            call.sender_identity_id == identity_id && call.sender_device_id == device_id;
        let invited_recipient = call.recipient_identity_id == identity_id
            && call.invited_devices.contains_key(&device_id);
        if (!accepted_sender && !original_sender && !invited_recipient)
            || call.kind != envelope.kind
        {
            return Err(CallError::InvalidParticipant);
        }
        if call.accepted_device_id.is_none()
            || !matches!(
                call.state,
                CallState::Connecting | CallState::Connected | CallState::Reconnecting
            )
        {
            return Err(CallError::InvalidState);
        }
        if !accepted_sender && !original_sender {
            return Err(CallError::InvalidState);
        }
        let (recipient_identity_id, recipient_device_id) = if original_sender {
            (
                call.recipient_identity_id,
                call.accepted_device_id.expect("accepted call has a device"),
            )
        } else {
            (call.sender_identity_id, call.sender_device_id)
        };
        call.state = CallState::Ended;
        call.pending_termination_acknowledgements.clear();
        call.pending_termination_acknowledgements
            .insert(recipient_device_id);
        call.termination_ack_expires_at = Some(
            crate::connection::now_millis().saturating_add(TERMINATION_ACK_TTL_MILLIS),
        );
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Ended {
            recipient_identity_id,
            recipient_device_id,
        })
    }

    pub fn cancel(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.sender_identity_id != identity_id || call.sender_device_id != device_id {
            return Err(CallError::InvalidParticipant);
        }
        if call.state != CallState::Ringing
            || call.accepted_device_id.is_some()
            || call.kind != envelope.kind
        {
            return Err(CallError::InvalidState);
        }
        let recipient_identity_id = call.recipient_identity_id;
        let mut recipient_devices: Vec<_> = call
            .invited_devices
            .iter()
            .filter_map(|(device_id, state)| {
                (*state == InvitationState::Pending).then_some(*device_id)
            })
            .collect();
        recipient_devices.sort_unstable();
        call.state = CallState::Cancelled;
        call.pending_termination_acknowledgements =
            recipient_devices.iter().copied().collect();
        call.termination_ack_expires_at = Some(
            crate::connection::now_millis().saturating_add(TERMINATION_ACK_TTL_MILLIS),
        );
        Self::record_event(&mut inner, envelope.event_id);
        Ok(CallOutcome::Cancelled {
            recipient_identity_id,
            recipient_devices,
        })
    }

    pub fn acknowledge_termination(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get_mut(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if call.kind != envelope.kind
            || !matches!(call.state, CallState::Ended | CallState::Cancelled)
            || call
                .termination_ack_expires_at
                .is_some_and(|expires_at| expires_at <= crate::connection::now_millis())
        {
            return Err(CallError::InvalidState);
        }
        if call.recipient_identity_id != identity_id
            || !call.pending_termination_acknowledgements.remove(&device_id)
        {
            return Err(CallError::InvalidParticipant);
        }
        let sender_identity_id = call.sender_identity_id;
        let sender_device_id = call.sender_device_id;
        let all_acknowledged = call.pending_termination_acknowledgements.is_empty();
        if all_acknowledged {
            inner.calls.remove(&envelope.call_id);
        }
        Self::record_event(&mut inner, envelope.event_id);
        Ok(if all_acknowledged {
            CallOutcome::TerminationAcknowledged {
                sender_identity_id,
                sender_device_id,
            }
        } else {
            CallOutcome::TerminationAckPending
        })
    }

    pub fn timeout(
        &self,
        envelope: &CallClientEnvelope,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Result<CallOutcome, CallError> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        Self::check_event_capacity(&mut inner, envelope.event_id)?;
        let call = inner
            .calls
            .get(&envelope.call_id)
            .ok_or(CallError::CallNotFound)?;
        if matches!(call.state, CallState::Ended | CallState::Cancelled) {
            return Err(CallError::InvalidState);
        }
        let sender = call.sender_identity_id == identity_id && call.sender_device_id == device_id;
        let recipient =
            call.recipient_identity_id == identity_id && call.accepted_device_id == Some(device_id);
        if (!sender && !recipient) || call.kind != envelope.kind {
            return Err(CallError::InvalidParticipant);
        }
        let expired = call
            .active_lease_expires_at
            .is_some_and(|expires_at| expires_at <= now_millis)
            || call
                .disconnected_participants
                .values()
                .any(|deadline| *deadline <= now_millis)
            || (call.accepted_device_id.is_none() && call.invitation_expires_at <= now_millis);
        if !expired {
            return Err(CallError::InvalidState);
        }
        let outcome = CallOutcome::TimedOut {
            sender_identity_id: call.sender_identity_id,
            sender_device_id: call.sender_device_id,
            recipient_identity_id: call.recipient_identity_id,
            recipient_device_id: call.accepted_device_id,
        };
        inner.calls.remove(&envelope.call_id);
        Self::record_event(&mut inner, envelope.event_id);
        Ok(outcome)
    }

    pub fn participant_disconnected(&self, identity_id: Uuid, device_id: Uuid) -> Vec<Uuid> {
        self.participant_disconnected_at(identity_id, device_id, crate::connection::now_millis())
    }

    fn participant_disconnected_at(
        &self,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Vec<Uuid> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        let call_ids: Vec<Uuid> = inner
            .calls
            .iter()
            .filter_map(|(call_id, call)| {
                let sender =
                    call.sender_identity_id == identity_id && call.sender_device_id == device_id;
                let accepted = call.accepted_device_id == Some(device_id)
                    && call.recipient_identity_id == identity_id;
                (sender || accepted)
                    .then_some(*call_id)
                    .filter(|_| !matches!(call.state, CallState::Ended | CallState::Cancelled))
            })
            .collect();
        for call_id in &call_ids {
            if let Some(call) = inner.calls.get_mut(call_id) {
                call.disconnected_participants.insert(
                    (identity_id, device_id),
                    now_millis.saturating_add(self.recovery_grace_millis),
                );
                if call.accepted_device_id.is_some() {
                    call.state = CallState::Reconnecting;
                }
            }
        }
        call_ids
    }

    pub fn participant_reconnected(
        &self,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Vec<Uuid> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        let mut resumed = Vec::new();
        for (call_id, call) in &mut inner.calls {
            let participant = (identity_id, device_id);
            if !matches!(call.state, CallState::Ended | CallState::Cancelled)
                && call
                .disconnected_participants
                .get(&participant)
                .is_some_and(|deadline| *deadline > now_millis)
            {
                call.disconnected_participants.remove(&participant);
                call.active_lease_expires_at =
                    Some(now_millis.saturating_add(self.active_lease_millis));
                if call.disconnected_participants.is_empty() && call.accepted_device_id.is_some() {
                    call.state = CallState::Connecting;
                }
                resumed.push(*call_id);
            }
        }
        resumed
    }

    pub fn expire(&self, now_millis: u64) -> Vec<ExpiredCall> {
        let mut inner = self.inner.lock().expect("call registry mutex");
        let expired_termination_acks: Vec<_> = inner
            .calls
            .iter()
            .filter_map(|(call_id, call)| {
                matches!(call.state, CallState::Ended | CallState::Cancelled)
                    .then_some(call.termination_ack_expires_at)
                    .flatten()
                    .filter(|expires_at| *expires_at <= now_millis)
                    .map(|_| *call_id)
            })
            .collect();
        for call_id in expired_termination_acks {
            inner.calls.remove(&call_id);
        }
        let expired_calls: Vec<(Uuid, ActiveCall)> = inner
            .calls
            .iter()
            .filter_map(|(call_id, call)| {
                if matches!(call.state, CallState::Ended | CallState::Cancelled) {
                    return None;
                }
                let invitation_expired =
                    call.accepted_device_id.is_none() && call.invitation_expires_at <= now_millis;
                let active_expired = call
                    .active_lease_expires_at
                    .is_some_and(|expires_at| expires_at <= now_millis);
                let recovery_expired = call
                    .disconnected_participants
                    .values()
                    .any(|deadline| *deadline <= now_millis);
                (invitation_expired || active_expired || recovery_expired)
                    .then_some((*call_id, call.clone()))
            })
            .collect();
        for (call_id, _) in &expired_calls {
            inner.calls.remove(call_id);
        }
        inner
            .seen_events
            .retain(|_, seen_at| seen_at.elapsed() < SEEN_EVENT_TTL);
        expired_calls
            .into_iter()
            .map(|(call_id, call)| {
                let mut invited_devices: Vec<_> = call.invited_devices.keys().copied().collect();
                invited_devices.sort_unstable();
                ExpiredCall {
                    call_id,
                    kind: call.kind,
                    sender_identity_id: call.sender_identity_id,
                    sender_device_id: call.sender_device_id,
                    recipient_identity_id: call.recipient_identity_id,
                    invited_devices,
                    accepted_device_id: call.accepted_device_id,
                }
            })
            .collect()
    }

    pub fn active_calls(&self) -> usize {
        self.inner.lock().expect("call registry mutex").calls.len()
    }

    pub fn pending_invitations_for(
        &self,
        identity_id: Uuid,
        device_id: Uuid,
        now_millis: u64,
    ) -> Vec<PendingCallInvitation> {
        self.inner
            .lock()
            .expect("call registry mutex")
            .calls
            .iter()
            .filter_map(|(call_id, call)| {
                (call.recipient_identity_id == identity_id
                    && call.state == CallState::Ringing
                    && call.accepted_device_id.is_none()
                    && call.invitation_expires_at > now_millis
                    && call.invited_devices.get(&device_id) == Some(&InvitationState::Pending))
                .then_some(PendingCallInvitation {
                    call_id: *call_id,
                    event_id: call.invitation_event_id,
                    sender_identity_id: call.sender_identity_id,
                    sender_device_id: call.sender_device_id,
                    recipient_identity_id: call.recipient_identity_id,
                    recipient_device_id: device_id,
                    kind: call.kind,
                    created_at: call.invitation_created_at,
                    expires_at: call.invitation_expires_at,
                })
            })
            .collect()
    }

    pub fn sender_for_call(&self, call_id: Uuid) -> Option<(Uuid, Uuid)> {
        self.inner
            .lock()
            .expect("call registry mutex")
            .calls
            .get(&call_id)
            .map(|call| (call.sender_identity_id, call.sender_device_id))
    }

    fn check_event_capacity(
        inner: &mut CallRegistryInner,
        event_id: Uuid,
    ) -> Result<(), CallError> {
        let now = Instant::now();
        inner
            .seen_events
            .retain(|_, seen_at| now.duration_since(*seen_at) < SEEN_EVENT_TTL);
        if inner.seen_events.contains_key(&event_id) {
            return Err(CallError::DuplicateEvent);
        }
        if inner.seen_events.len() >= CALL_MAX_SEEN_EVENTS {
            return Err(CallError::CapacityExceeded);
        }
        Ok(())
    }

    fn record_event(inner: &mut CallRegistryInner, event_id: Uuid) {
        inner.seen_events.insert(event_id, Instant::now());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::CallKind;
    use std::sync::{Arc, Barrier};
    use std::thread;

    fn envelope(call_id: Uuid, event_id: Uuid, recipient: Uuid) -> CallClientEnvelope {
        CallClientEnvelope {
            protocol_version: crate::protocol::CALL_PROTOCOL_VERSION,
            call_id,
            event_id,
            recipient_identity_id: recipient,
            recipient_device_id: None,
            kind: CallKind::Voice,
            created_at: 1_000,
            expires_at: u64::MAX,
        }
    }

    #[test]
    fn invite_accept_and_second_accept_are_atomic() {
        let registry = Arc::new(CallRegistry::default());
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let device_a = Uuid::from_u128(4);
        let device_b = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);

        assert!(matches!(
            registry.invite(
                &envelope(call_id, Uuid::from_u128(11), recipient),
                sender_identity,
                sender_device,
                vec![device_a, device_b],
            ),
            Ok(CallOutcome::Invited { .. })
        ));

        let barrier = Arc::new(Barrier::new(3));
        let mut handles = Vec::new();
        for (device, event_number) in [(device_a, 12), (device_b, 13)] {
            let registry = Arc::clone(&registry);
            let barrier = Arc::clone(&barrier);
            handles.push(thread::spawn(move || {
                barrier.wait();
                let result = registry.accept(
                    &envelope(call_id, Uuid::from_u128(event_number), recipient),
                    recipient,
                    device,
                );
                result
            }));
        }

        barrier.wait();

        let outcomes: Vec<_> = handles
            .into_iter()
            .map(|handle| handle.join().unwrap())
            .collect();
        assert_eq!(
            outcomes
                .iter()
                .filter(|result| matches!(result, Ok(CallOutcome::Accepted { .. })))
                .count(),
            1
        );
        assert!(
            outcomes
                .iter()
                .any(|result| { matches!(result, Err(CallError::CallAlreadyAccepted)) })
        );
    }

    #[test]
    fn pending_invite_replay_is_device_bound_and_expires_with_the_invitation() {
        let registry = CallRegistry::new(1, 120, 30);
        let sender_identity = Uuid::from_u128(31);
        let sender_device = Uuid::from_u128(32);
        let recipient = Uuid::from_u128(33);
        let device = Uuid::from_u128(34);
        let call_id = Uuid::from_u128(35);
        let event_id = Uuid::from_u128(36);

        assert!(matches!(
            registry.invite_at(
                &envelope(call_id, event_id, recipient),
                sender_identity,
                sender_device,
                vec![device],
                1_000,
            ),
            Ok(CallOutcome::Invited { .. })
        ));

        let pending = registry.pending_invitations_for(recipient, device, 1_999);
        assert_eq!(pending.len(), 1);
        assert_eq!(pending[0].call_id, call_id);
        assert_eq!(pending[0].event_id, event_id);
        assert_eq!(pending[0].created_at, 1_000);
        assert_eq!(pending[0].expires_at, 2_000);
        assert!(
            registry
                .pending_invitations_for(recipient, Uuid::from_u128(37), 1_999)
                .is_empty()
        );
        assert!(
            registry
                .pending_invitations_for(recipient, device, 2_000)
                .is_empty()
        );
    }

    #[test]
    fn duplicate_event_does_not_transition_twice() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        let event_id = Uuid::from_u128(11);
        let invite = envelope(call_id, event_id, recipient);

        assert!(
            registry
                .invite(
                    &invite,
                    sender_identity,
                    sender_device,
                    vec![recipient_device],
                )
                .is_ok()
        );
        assert!(matches!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                recipient_device,
            ),
            Ok(CallOutcome::Accepted { .. })
        ));
        assert_eq!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                recipient_device,
            ),
            Err(CallError::DuplicateEvent)
        );
    }

    #[test]
    fn partial_rejection_keeps_call_until_all_devices_reject() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let device_a = Uuid::from_u128(4);
        let device_b = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);

        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient),
                sender_identity,
                sender_device,
                vec![device_a, device_b],
            )
            .unwrap();
        assert!(matches!(
            registry.reject(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                device_a,
            ),
            Ok(CallOutcome::RejectedPending)
        ));
        assert!(matches!(
            registry.reject(
                &envelope(call_id, Uuid::from_u128(13), recipient),
                recipient,
                device_b,
            ),
            Ok(CallOutcome::Rejected {
                sender_identity_id,
                sender_device_id,
            }) if sender_identity_id == Uuid::from_u128(1)
                && sender_device_id == Uuid::from_u128(2)
        ));
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn a_device_response_is_final_and_cannot_be_replaced() {
        let registry = CallRegistry::default();
        let recipient = Uuid::from_u128(3);
        let device_a = Uuid::from_u128(4);
        let device_b = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient),
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                vec![device_a, device_b],
            )
            .unwrap();
        registry
            .reject(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                device_a,
            )
            .unwrap();

        assert_eq!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(13), recipient),
                recipient,
                device_a,
            ),
            Err(CallError::InvalidState)
        );
        assert_eq!(
            registry.busy(
                &envelope(call_id, Uuid::from_u128(14), recipient),
                recipient,
                device_a,
            ),
            Err(CallError::InvalidState)
        );
        assert!(matches!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(15), recipient),
                recipient,
                device_b,
            ),
            Ok(CallOutcome::Accepted { .. })
        ));
    }

    #[test]
    fn unauthorized_participant_cannot_accept_end_or_cancel() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let outsider = Uuid::from_u128(5);
        let outsider_device = Uuid::from_u128(6);
        let call_id = Uuid::from_u128(10);

        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        assert_eq!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                outsider,
                outsider_device,
            ),
            Err(CallError::InvalidParticipant)
        );
        assert_eq!(
            registry.end(
                &envelope(call_id, Uuid::from_u128(13), recipient),
                outsider,
                outsider_device,
            ),
            Err(CallError::InvalidParticipant)
        );
        assert_eq!(
            registry.cancel(
                &envelope(call_id, Uuid::from_u128(14), recipient),
                outsider,
                outsider_device,
            ),
            Err(CallError::InvalidParticipant)
        );
    }

    #[test]
    fn participant_disconnect_has_a_recovery_window() {
        let registry = CallRegistry::new(30, 120, 30);
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);

        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        registry
            .accept(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                recipient_device,
            )
            .unwrap();
        let disconnected_at = crate::connection::now_millis();
        assert_eq!(
            registry.participant_disconnected_at(sender_identity, sender_device, disconnected_at,),
            vec![call_id]
        );
        assert_eq!(registry.active_calls(), 1);
        assert!(registry.expire(disconnected_at + 29_999).is_empty());
        assert_eq!(registry.expire(disconnected_at + 30_000).len(), 1);
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn reconnect_within_grace_restores_the_call_lease() {
        let registry = CallRegistry::new(30, 120, 30);
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        registry
            .accept(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
            )
            .unwrap();
        let disconnected_at = crate::connection::now_millis();
        registry.participant_disconnected_at(sender_identity, sender_device, disconnected_at);

        assert_eq!(
            registry.participant_reconnected(
                sender_identity,
                sender_device,
                disconnected_at + 10_000
            ),
            vec![call_id]
        );
        assert!(registry.expire(disconnected_at + 31_000).is_empty());
        assert_eq!(registry.active_calls(), 1);
    }

    #[test]
    fn reconnect_after_grace_does_not_restore_the_call() {
        let registry = CallRegistry::new(30, 120, 30);
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        registry
            .invite_at(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
                1_000,
            )
            .unwrap();
        registry
            .accept_at(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
                1_500,
            )
            .unwrap();
        registry.participant_disconnected_at(sender_identity, sender_device, 2_000);

        assert!(
            registry
                .participant_reconnected(sender_identity, sender_device, 32_000)
                .is_empty()
        );
        assert_eq!(registry.expire(32_000).len(), 1);
    }

    #[test]
    fn invitation_expiry_is_server_controlled_and_separate_from_active_lease() {
        let registry = CallRegistry::new(1, 120, 30);
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        let invite = envelope(call_id, Uuid::from_u128(11), recipient);
        registry
            .invite_at(
                &invite,
                sender_identity,
                sender_device,
                vec![recipient_device],
                1_000,
            )
            .unwrap();
        registry
            .accept_at(
                &envelope(call_id, Uuid::from_u128(12), recipient),
                recipient,
                recipient_device,
                1_500,
            )
            .unwrap();
        assert!(registry.expire(2_000).is_empty());
        assert_eq!(registry.active_calls(), 1);
        assert_eq!(registry.expire(121_500).len(), 1);
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn call_heartbeat_renews_only_authorized_active_call_lease() {
        let registry = CallRegistry::new(30, 120, 30);
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let outsider = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);
        registry
            .invite_at(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
                1_000,
            )
            .unwrap();
        registry
            .accept_at(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
                1_500,
            )
            .unwrap();

        assert_eq!(
            registry.heartbeat(
                &envelope(call_id, Uuid::from_u128(13), recipient_identity),
                sender_identity,
                sender_device,
                100_000,
            ),
            Ok(CallOutcome::Heartbeat)
        );
        assert_eq!(
            registry.heartbeat(
                &envelope(call_id, Uuid::from_u128(14), recipient_identity),
                outsider,
                Uuid::from_u128(6),
                110_000,
            ),
            Err(CallError::InvalidParticipant)
        );
        assert_eq!(
            registry.heartbeat(
                &envelope(call_id, Uuid::from_u128(15), recipient_identity),
                sender_identity,
                sender_device,
                105_000,
            ),
            Err(CallError::RateLimited)
        );
        assert!(registry.expire(121_500).is_empty());
        assert_eq!(registry.expire(220_000).len(), 1);
    }

    #[test]
    fn connected_transition_requires_a_participant_and_returns_canonical_route() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        registry
            .accept(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
            )
            .unwrap();
        let forged_route = envelope(call_id, Uuid::from_u128(13), Uuid::from_u128(5));

        assert_eq!(
            registry.connected(
                &forged_route,
                sender_identity,
                sender_device,
                crate::connection::now_millis()
            ),
            Ok(CallOutcome::Connected {
                recipient_identity_id: recipient_identity,
                recipient_device_id: recipient_device,
            })
        );
        assert_eq!(
            registry.connected(
                &envelope(call_id, Uuid::from_u128(14), recipient_identity),
                Uuid::from_u128(5),
                Uuid::from_u128(6),
                crate::connection::now_millis()
            ),
            Err(CallError::InvalidParticipant)
        );
    }

    #[test]
    fn expired_invitation_is_removed_without_acceptance() {
        let registry = CallRegistry::new(1, 120, 30);
        let invite = envelope(Uuid::from_u128(10), Uuid::from_u128(11), Uuid::from_u128(3));
        registry
            .invite_at(
                &invite,
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                vec![Uuid::from_u128(4)],
                1_000,
            )
            .unwrap();
        assert!(registry.expire(1_999).is_empty());
        assert_eq!(registry.expire(2_000).len(), 1);
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn event_deduplication_has_a_hard_capacity_limit() {
        let mut registry = CallRegistry::default();
        let inner = registry.inner.get_mut().unwrap();
        inner.seen_events = (0..CALL_MAX_SEEN_EVENTS)
            .map(|index| (Uuid::from_u128(index as u128 + 1), Instant::now()))
            .collect();
        let invite = envelope(
            Uuid::from_u128(10),
            Uuid::from_u128(CALL_MAX_SEEN_EVENTS as u128 + 2),
            Uuid::from_u128(3),
        );

        assert_eq!(
            registry.invite(
                &invite,
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                vec![Uuid::from_u128(4)],
            ),
            Err(CallError::CapacityExceeded)
        );
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn terminal_routing_uses_registered_participants_not_client_recipient() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let forged_identity = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        registry
            .accept(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
            )
            .unwrap();
        assert_eq!(
            registry.cancel(
                &envelope(call_id, Uuid::from_u128(14), recipient_identity),
                sender_identity,
                sender_device,
            ),
            Err(CallError::InvalidState)
        );
        let mut forged_end = envelope(call_id, Uuid::from_u128(13), forged_identity);
        forged_end.recipient_device_id = Some(Uuid::from_u128(6));

        assert_eq!(
            registry.end(&forged_end, sender_identity, sender_device),
            Ok(CallOutcome::Ended {
                recipient_identity_id: recipient_identity,
                recipient_device_id: recipient_device,
            })
        );
    }

    #[test]
    fn cancelled_invitation_is_retained_until_each_pending_device_acknowledges() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device_a = Uuid::from_u128(4);
        let recipient_device_b = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device_a, recipient_device_b],
            )
            .unwrap();

        assert_eq!(
            registry.cancel(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                sender_identity,
                sender_device,
            ),
            Ok(CallOutcome::Cancelled {
                recipient_identity_id: recipient_identity,
                recipient_devices: vec![recipient_device_a, recipient_device_b],
            })
        );
        assert_eq!(registry.active_calls(), 1);
        assert_eq!(
            registry.acknowledge_termination(
                &envelope(call_id, Uuid::from_u128(13), recipient_identity),
                Uuid::from_u128(6),
                Uuid::from_u128(7),
            ),
            Err(CallError::InvalidParticipant)
        );
        assert_eq!(
            registry.acknowledge_termination(
                &envelope(call_id, Uuid::from_u128(14), recipient_identity),
                recipient_identity,
                recipient_device_a,
            ),
            Ok(CallOutcome::TerminationAckPending)
        );
        assert_eq!(registry.active_calls(), 1);
        assert_eq!(
            registry.acknowledge_termination(
                &envelope(call_id, Uuid::from_u128(15), recipient_identity),
                recipient_identity,
                recipient_device_b,
            ),
            Ok(CallOutcome::TerminationAcknowledged {
                sender_identity_id: sender_identity,
                sender_device_id: sender_device,
            })
        );
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn ended_call_waits_for_ack_but_expires_without_a_timeout_event() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();
        registry
            .accept(
                &envelope(call_id, Uuid::from_u128(12), recipient_identity),
                recipient_identity,
                recipient_device,
            )
            .unwrap();
        registry
            .end(
                &envelope(call_id, Uuid::from_u128(13), recipient_identity),
                sender_identity,
                sender_device,
            )
            .unwrap();

        assert_eq!(registry.active_calls(), 1);
        assert!(registry.expire(u64::MAX).is_empty());
        assert_eq!(registry.active_calls(), 0);
    }

    #[test]
    fn ringing_and_accept_return_canonical_route_atomically() {
        let registry = CallRegistry::default();
        let sender_identity = Uuid::from_u128(1);
        let sender_device = Uuid::from_u128(2);
        let recipient_identity = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let forged_identity = Uuid::from_u128(5);
        let call_id = Uuid::from_u128(10);
        registry
            .invite(
                &envelope(call_id, Uuid::from_u128(11), recipient_identity),
                sender_identity,
                sender_device,
                vec![recipient_device],
            )
            .unwrap();

        assert_eq!(
            registry.ringing(
                &envelope(call_id, Uuid::from_u128(12), forged_identity),
                recipient_identity,
                recipient_device,
            ),
            Ok(CallOutcome::Ringing {
                sender_identity_id: sender_identity,
                sender_device_id: sender_device,
            })
        );
        assert_eq!(
            registry.accept(
                &envelope(call_id, Uuid::from_u128(13), forged_identity),
                recipient_identity,
                recipient_device,
            ),
            Ok(CallOutcome::Accepted {
                sender_identity_id: sender_identity,
                sender_device_id: sender_device,
                recipient_identity_id: recipient_identity,
                recipient_device_id: recipient_device,
                cancelled_devices: vec![],
            })
        );
    }

    #[test]
    fn client_cannot_force_timeout_before_server_deadline() {
        let registry = CallRegistry::new(30, 120, 30);
        let caller = Uuid::from_u128(1);
        let call_id = Uuid::from_u128(10);
        registry
            .invite_at(
                &envelope(call_id, Uuid::from_u128(11), Uuid::from_u128(3)),
                caller,
                Uuid::from_u128(2),
                vec![Uuid::from_u128(4)],
                1_000,
            )
            .unwrap();
        assert_eq!(
            registry.timeout(
                &envelope(call_id, Uuid::from_u128(12), Uuid::from_u128(3)),
                caller,
                Uuid::from_u128(2),
                1_001,
            ),
            Err(CallError::InvalidState)
        );
        assert_eq!(registry.active_calls(), 1);
    }
}
