use keygo_core::{AccountRootKey, Sealed};
use keygo_opaque::{RegistrationRequest, RegistrationResponse, RegistrationUpload};
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize)]
pub struct PasswordStartRequest {
    pub registration_request: RegistrationRequest,
}

#[derive(Serialize, Deserialize)]
pub struct PasswordFinishRequest {
    pub registration_upload: RegistrationUpload,
    pub wrapped_ark: Sealed<AccountRootKey>,
}

#[derive(Serialize, Deserialize)]
pub struct PasswordStartResponse {
    pub registration_response: RegistrationResponse,
}
