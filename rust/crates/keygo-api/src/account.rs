use keygo_opaque::{RegistrationRequest, RegistrationResponse};
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize)]
pub struct PasswordStartRequest {
    pub registration_request: RegistrationRequest,
}

#[derive(Serialize, Deserialize)]
pub struct PasswordStartResponse {
    pub registration_response: RegistrationResponse,
}
