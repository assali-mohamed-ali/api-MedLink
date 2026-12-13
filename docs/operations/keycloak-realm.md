# Check Keycloak realm drift

Use this check with a private partial export of `medlink` from the environment being verified.
In the Keycloak admin console, use the partial export action with clients, groups and roles selected.
Use the authorized private administration route and store the export in a file readable only by the operator.
Never upload the export as a CI artifact.

From the API checkout at the release commit, run:

```sh
python3 keycloak/check_realm_drift.py /path/to/private-realm-export.json \
  --bff-base-url https://staging.med-l.ink \
  --default-groups-json /path/to/private-default-groups.json
```

If the partial export omits `defaultGroups`, capture the private `GET /admin/realms/medlink/default-groups` response during the same readback. An explicit empty array proves there are no default groups. Missing, malformed or conflicting evidence returns exit 2.

Every required group needs explicit subgroup evidence (`subGroups` or
`subGroupCount`) and a `clientRoles` mapping. If the partial export omits those
fields, obtain the child count or list from the private group readback and derive
the client-role mapping from that group's private role-mappings response.
Use an empty object only when the readback confirms there are no client mappings.
An omitted section makes the result unverifiable.

Use the approved production BFF origin for production. Exit 0 means the selected contract matches. Exit 1
returns the fields that differ. Exit 2 means the input could not be verified. The output contains only
baseline field identifiers and the result. It never includes observed values or stored credentials.

The check covers selected realm policies, role definitions, group role mappings, default groups, client
authentication settings, BFF redirect origins and its realm-role mapper. Partial export omits user
assignments, including service-account mappings. Verify those privately in Keycloak. Also verify deployed
issuer endpoints, required actions, email transport and administrator MFA through the authorized console
and the isolated staging acceptance accounts.

The command has no network access and makes no changes. For approved production corrections, take a
configuration backup through the private administration path, record the exact settings before applying
the change, and keep rollback instructions for those fields. Applying a partial export wholesale can
replace existing mappings. Use field-level changes and rerun the check with a fresh export after a
correction or rollback. See the [Keycloak partial export API](https://www.keycloak.org/docs-api/latest/rest-api/index.html#_post_adminrealmsrealm_partial_export).

## Reconcile an approved realm policy change

Run the policy tool from the reviewed API revision. Use a short-lived administration token supplied as
`MEDLINK_KEYCLOAK_OPERATOR_TOKEN` through the approved private environment. Coordinate an operator maintenance
window so policy changes cannot race with another administrator. Take the configuration backup first.

Create a private plan for the fields under review. Planning reads Keycloak and writes a new local file with mode 0600.

```sh
python3 keycloak/reconcile_realm_policy.py --origin "$KEYCLOAK_PRIVATE_ORIGIN" \
  plan /private/medlink-policy.json --field failureFactor
```

Inspect the before and after values privately. Record the plan's printed SHA-256 in the change approval, then apply
using that exact digest. Apply and rollback require an exclusive lease file on the authorized maintenance host and
refuse while another lease exists.

```sh
python3 keycloak/reconcile_realm_policy.py --origin "$KEYCLOAK_PRIVATE_ORIGIN" \
  apply /private/medlink-policy.json --approved-sha256 "$APPROVED_PLAN_SHA256" \
  --lock-file /run/medlink/keycloak-policy.lock
```

The lease is the mechanical exclusion for concurrent tool runs. The maintenance window remains the control for
console or API changes made by another administrator: the Keycloak admin API has no supported conditional update
for a realm representation, so the tool cannot atomically compare-and-swap the selected fields. Freeze other
administrator changes for the window, take the backup first, and record who was on duty. The tool still re-reads
the realm and refuses a plan whose approved fields changed before the write; a change to a different managed field
is left untouched. If a write is interrupted, inspect the realm and the lease before repeating it.

Keep the plan private. Use its digest, status, and reported field names in the operations record. If the command
fails or is interrupted, read the realm before deciding whether to repeat the command. An approved rollback uses
`rollback` with the same plan and digest and the same lease. Apply and rollback both verify the resulting values.
The lock is released when the command exits.
