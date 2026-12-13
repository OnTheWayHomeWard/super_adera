# partner-service

Partner platform for Adera (Spring Boot, own Postgres database `partners`): the companies behind mini apps, the people who sign in to
the partner portal, their per-app roles, KYC documents and the change requests partners file.

* Admin API `/admin/api/v1` (staff, behind the gateway's staff forward-auth; VIEWER reads, ADMIN and above change, every change in the
  central audit log): `/partners` (create with the owner, company, KYC status, suspend, owner change, app links, members),
  `/partners/{id}/documents` (upload, request a document of a type, review, presigned download), `/document-types`,
  `/partner-requests` (approve: applied through registry-service as the approving staff member; decline with a reason; messages).
* Portal API `/partner/api/v1` (partners, behind the gateway's partner forward-auth `/internal/auth/partner`: Kratos session of
  schema `partner`, aal2, active member of an active partner): `/me`, `/apps/{id}` (+ `/capabilities`, `/users/stats`, `/users`,
  `/reviews`, `/reports`), `/requests`, `/team` (owner), `/company`, `/documents`, `/me/sessions`, `/audit` (owner).
  Roles per app: OWNER, MANAGER, DEVELOPER, FINANCE, VIEWER (see `AppRole`). Someone else's app answers 404.
* Internal API (needs `X-Internal-Secret`): `GET /internal/partner-access/{memberId}` and `GET /internal/app-partner/{appId}` for
  payment-service.
* Partner identities: Kratos schema `partner` (traits email, name, phone), created only here through the Kratos admin API; sign-in is
  an emailed code plus an authenticator app. Removing a member or suspending the partner signs them out (sessions revoked).
  Invitations go through notification-service's email path (`/internal/kratos/email`, template type `partner_invite`).
* Read models never name a user: user counts and the app's pseudonymous ids with consent choices come from user-service, reviews
  and reports (without the reporter) from registry-service and user-service.
* KYC documents: PDF, PNG or JPEG (checked by content), at most 10 MB, in the private bucket `adera-partner-documents` (RustFS);
  downloads are 5-minute presigned links.
* Config: `application.yml`. Tests: `./mvnw verify` (needs Docker for Testcontainers).
