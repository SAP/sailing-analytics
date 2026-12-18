#!/bin/bash
# Download release tar ball and release-notes.txt into the current working directory
# and echo the .tar.gz file name to the standard output if found. If no release is found
# for the prefix specified, nothing is sent to the standard output. The exit status will
# be 0 in this case, too; only invalid arguments lead to a non-zero exit status (2).
#
# Usage:
#   ./github-download-release-assets.sh [-t {token}] {release-name-prefix} {repository-name}
# For example:
#   ./github-download-release-assets.sh main- eclipse-sailing-analytics/sailing-analytics
# which will download the latest release tar.gz and release-notes.txt of the main branch (main-xxxxxxxxxxx).
# Note the "-" at the end of the "main-" prefix specifier; this way we're making name
# clashes with releases whose name happens to start with "main" unlikely. This
# also suggests you shouldn't name releases "main-abcde-xxxxxxxxxxxx" because they would
# produce false matches for the "main-" prefix.
#
# A GitHub token is optional. For public repositories it is not required for access, but
# authenticated requests are subject to a much higher API rate limit (5,000 instead of 60
# requests per hour, the latter counted per IP address, possibly shared with others, e.g.,
# behind a NAT gateway). The token is taken from the -t option or, if that is not used, from
# the GITHUB_TOKEN environment variable, as with GitHub Actions and many GitHub tools. Prefer
# the environment variable: unlike command line arguments, it is not visible to other users
# of the machine, e.g., through "ps". Without a token, the requests are sent unauthenticated.
#
# Deprecated: the former form with the token as the first of three positional arguments,
#   ./github-download-release-assets.sh {token} {release-name-prefix} {repository-name}
# is still accepted for a transition period, printing a warning to the standard error.
usage() {
  echo "Usage: $0 [-t {token}] {release-name-prefix} {repository-name}" >&2
  echo "The token may alternatively be provided in the GITHUB_TOKEN environment variable; it is optional." >&2
}
BEARER_TOKEN="${GITHUB_TOKEN}"
while getopts "t:h" option; do
  case "${option}" in
    t) BEARER_TOKEN="${OPTARG}";;
    h) usage
       exit 0;;
    *) usage
       exit 2;;
  esac
done
shift $(( OPTIND - 1 ))
if [ "$#" -eq 3 ]; then
  echo "Warning: passing the token as first of three arguments to $0 is deprecated; use the GITHUB_TOKEN environment variable or the -t option instead." >&2
  BEARER_TOKEN="${1}"
  shift
fi
if [ "$#" -ne 2 ]; then
  usage
  exit 2
fi
RELEASE_NAME_PREFIX="${1}"
GITHUB_REPOSITORY="${2}"
AUTHORIZATION_HEADER=()
if [ -n "${BEARER_TOKEN}" ]; then
  AUTHORIZATION_HEADER=( -H "Authorization: Bearer ${BEARER_TOKEN}" )
fi
RELEASES=$( curl -L "${AUTHORIZATION_HEADER[@]}" https://api.github.com/repos/${GITHUB_REPOSITORY}/releases 2>/dev/null )
RELEASE_NOTES_TXT_ASSET_ID=$( echo "${RELEASES}" | jq -r 'sort_by(.published_at) | reverse | map(select(.name | startswith("'${RELEASE_NAME_PREFIX}'")))[0].assets[] | select(.content_type=="text/plain").id' 2>/dev/null)
if [ "$?" -ne "0" ]; then
  echo "No release with prefix ${RELEASE_NAME_PREFIX} found. Not trying to download/upload anything." >&2
else
  RELEASE_TAR_GZ_ASSET_ID=$( echo "${RELEASES}" | jq -r 'sort_by(.published_at) | reverse | map(select(.name | startswith("'${RELEASE_NAME_PREFIX}'")))[0].assets[] | select(.content_type as $ct | ["application/x-tar","application/gzip","application/x-gzip","application/x-compressed-tar"] | index($ct)).id' )
  RELEASE_FULL_NAME=$( echo "${RELEASES}" | jq -r 'sort_by(.published_at) | reverse | map(select(.name | startswith("'${RELEASE_NAME_PREFIX}'")))[0].assets[] | select(.content_type as $ct | ["application/x-tar","application/gzip","application/x-gzip","application/x-compressed-tar"] | index($ct)).name' | sed -e 's/\.tar\.gz$//')
  RELEASE_NAME=$( echo ${RELEASE_FULL_NAME} | sed -e 's/^\(.*\)-\([0-9]*\)$/\1/' )
  RELEASE_TIMESTAMP=$( echo ${RELEASE_FULL_NAME} | sed -e 's/^\(.*\)-\([0-9]*\)$/\2/' )
  echo "Found release ${RELEASE_FULL_NAME} with name ${RELEASE_NAME} and time stamp ${RELEASE_TIMESTAMP}, notes ID is ${RELEASE_NOTES_TXT_ASSET_ID}, tarball ID is ${RELEASE_TAR_GZ_ASSET_ID}" >&2
  RELEASE_TAR_GZ_FILE_NAME="${RELEASE_FULL_NAME}.tar.gz"
  curl -o "${RELEASE_TAR_GZ_FILE_NAME}" -L -H 'Accept: application/octet-stream' "${AUTHORIZATION_HEADER[@]}" 'https://api.github.com/repos/'${GITHUB_REPOSITORY}'/releases/assets/'${RELEASE_TAR_GZ_ASSET_ID}
  curl -o release-notes.txt -L -H 'Accept: application/octet-stream' "${AUTHORIZATION_HEADER[@]}" 'https://api.github.com/repos/'${GITHUB_REPOSITORY}'/releases/assets/'${RELEASE_NOTES_TXT_ASSET_ID}
  echo "${RELEASE_TAR_GZ_FILE_NAME}"
fi
