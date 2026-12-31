#!/usr/bin/env bash
# Run on the owner's trusted computer with keytool, gh and jq on PATH.
set +x
set -euo pipefail
umask 077
if (( $# != 2 )); then
    echo "Usage: bash $0 KEYSTORE.p12 ENCRYPTED_BACKUP_PATH.p12" >&2
    exit 2
fi

repo=reallaborious/NewPipe
environment=newpipe-plus-release
branch=downloaded-playlists
keystore=$(realpath -m -- "$1")
backup=$(realpath -m -- "$2")
checkout=$(git -C "$(dirname -- "$0")" rev-parse --show-toplevel)
for path in "$keystore" "$backup"; do
    if [[ "$path" == "$checkout" || "$path" == "$checkout/"* || ! -d "$(dirname -- "$path")" ]]; then
        echo 'Use existing directories outside the repository for the keystore and its backup.' >&2
        exit 1
    fi
done
if [[ "$keystore" == "$backup" || "$keystore" -ef "$backup" ]] ||
    [[ $(dirname -- "$keystore") == "$(dirname -- "$backup")" ]]; then
    echo 'Put the backup in a different directory on storage you control.' >&2
    exit 1
fi

gh auth status --hostname github.com
gh repo view "$repo" --json isPrivate,viewerPermission --jq '.isPrivate == false and .viewerPermission == "ADMIN"' | grep -qx true
owner_id=$(gh api user --jq '.id')
[[ "$owner_id" =~ ^[1-9][0-9]*$ ]]
environments=$(gh api --paginate "repos/$repo/environments" --jq '.environments[].name')
if ! grep -Fxq "$environment" <<<"$environments"; then
    jq -n --argjson id "$owner_id" '{
        reviewers: [{type: "User", id: $id}],
        prevent_self_review: false,
        deployment_branch_policy: {protected_branches: false, custom_branch_policies: true}
    }' | gh api --method PUT "repos/$repo/environments/$environment" --input - > /dev/null
fi
gh api "repos/$repo/environments/$environment" |
    jq -e --argjson id "$owner_id" '
        .deployment_branch_policy.custom_branch_policies == true and
        any(.protection_rules[]; .type == "required_reviewers"
            and (.prevent_self_review | not)
            and any(.reviewers[]; .type == "User" and .reviewer.id == $id))
    ' > /dev/null
policies=$(gh api --paginate "repos/$repo/environments/$environment/deployment-branch-policies" \
    --jq '.branch_policies[] | [.type, .name] | join(":")')
if [[ -z "$policies" ]]; then
    gh api --method POST "repos/$repo/environments/$environment/deployment-branch-policies" \
        -f name="$branch" -f type=branch > /dev/null
elif [[ "$policies" != "branch:$branch" ]]; then
    echo "Restrict $environment to branch $branch before provisioning secrets." >&2
    exit 1
fi

pinned=$(gh variable list --repo "$repo" --env "$environment" --json name,value \
    --jq '.[] | select(.name == "PLUS_CERT_SHA256") | .value')
if [[ ! -f "$keystore" && ( -n "$pinned" || -e "$backup" ) ]]; then
    echo 'Restore the existing keystore from its backup before continuing.' >&2
    exit 1
fi

IFS= read -rsp 'Keystore password from your password manager (at least 16 characters): ' NEWPIPE_PLUS_KEYSTORE_PASSWORD
printf '\n'
[[ ${#NEWPIPE_PLUS_KEYSTORE_PASSWORD} -ge 16 ]]
export NEWPIPE_PLUS_KEYSTORE_PASSWORD
temp=
trap 'unset NEWPIPE_PLUS_KEYSTORE_PASSWORD; if [[ -n "$temp" ]]; then rm -rf -- "$temp"; fi' EXIT
if [[ ! -f "$keystore" ]]; then
    IFS= read -rsp 'Confirm the new keystore password: ' confirmation
    printf '\n'
    [[ "$NEWPIPE_PLUS_KEYSTORE_PASSWORD" == "$confirmation" ]]
    unset confirmation
    temp=$(mktemp -d "$(dirname -- "$keystore")/.newpipe-plus.XXXXXXXX")
    keytool -genkeypair -storetype PKCS12 -keystore "$temp/key.p12" -alias newpipe-plus \
        -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=NewPipe Plus' \
        -storepass:env NEWPIPE_PLUS_KEYSTORE_PASSWORD
    ln -T -- "$temp/key.p12" "$keystore"
fi

certificate() {
    keytool -exportcert -keystore "$1" -alias newpipe-plus -storepass:env NEWPIPE_PLUS_KEYSTORE_PASSWORD |
        sha256sum | cut -d' ' -f1
}
fingerprint=$(certificate "$keystore")
[[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]]
if [[ -n "$pinned" && "$pinned" != "$fingerprint" ]]; then
    echo 'This keystore differs from the certificate already pinned to the release environment.' >&2
    exit 1
fi
if [[ ! -e "$backup" ]]; then
    (set -o noclobber; cat "$keystore" > "$backup")
fi
cmp "$keystore" "$backup"
test "$(certificate "$backup")" = "$fingerprint"

gh variable set PLUS_CERT_SHA256 --repo "$repo" --env "$environment" --body "$fingerprint"
base64 < "$keystore" | tr -d '\n' | gh secret set PLUS_KEYSTORE_BASE64 --repo "$repo" --env "$environment"
printf '%s' "$NEWPIPE_PLUS_KEYSTORE_PASSWORD" | gh secret set PLUS_KEYSTORE_PASSWORD --repo "$repo" --env "$environment"

printf 'Verified encrypted backup and configured Actions signing. Certificate SHA-256 %s\n' "$fingerprint"
