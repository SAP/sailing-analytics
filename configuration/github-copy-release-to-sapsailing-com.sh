#!/bin/bash
# Download the latest release tar ball and release-notes.txt for a release name prefix from the
# SAP/sailing-analytics GitHub repository and copy them to releases.sapsailing.com.
#
# Usage:
#   ./github-copy-release-to-sapsailing-com.sh [-t {token}] {release-name-prefix}
# For example:
#   ./github-copy-release-to-sapsailing-com.sh main-
#
# which will download the latest build of the main branch (main-xxxxxxxxxxx) and upload
# it to releases.sapsailing.com.
# Note the "-" at the end of the "main-" prefix specifier; this way we're making name
# clashes with releases whose name happens to start with "main" unlikely. This
# also suggests you shouldn't name releases "main-abcde-xxxxxxxxxxxx" because they would
# produce false matches for the "main-" prefix.
#
# The GitHub token is optional; it is taken from the -t option or, if that is not used, from the
# GITHUB_TOKEN environment variable (preferred, as it is not visible through "ps"), and passed on to
# github-download-release-assets.sh; see there for details.
#
# Deprecated: the former form with the token as the first of two positional arguments,
#   ./github-copy-release-to-sapsailing-com.sh {token} {release-name-prefix}
# is still accepted for a transition period, printing a warning to the standard error.
usage() {
  echo "Usage: $0 [-t {token}] {release-name-prefix}" >&2
  echo "The token may alternatively be provided in the GITHUB_TOKEN environment variable; it is optional." >&2
}
while getopts "t:h" option; do
  case "${option}" in
    t) GITHUB_TOKEN="${OPTARG}";;
    h) usage
       exit 0;;
    *) usage
       exit 2;;
  esac
done
shift $(( OPTIND - 1 ))
if [ "$#" -eq 2 ]; then
  echo "Warning: passing the token as first of two arguments to $0 is deprecated; use the GITHUB_TOKEN environment variable or the -t option instead." >&2
  GITHUB_TOKEN="${1}"
  shift
fi
if [ "$#" -ne 1 ]; then
  usage
  exit 2
fi
export GITHUB_TOKEN
RELEASE_NAME_PREFIX="${1}"
RELEASE_TAR_GZ_FILE_NAME=$( `dirname "${0}"`/github-download-release-assets.sh "${RELEASE_NAME_PREFIX}" SAP/sailing-analytics )
if [ "${RELEASE_TAR_GZ_FILE_NAME}" != "" ]; then
  RELEASE_NAME=$( echo ${RELEASE_TAR_GZ_FILE_NAME} | sed -e 's/^\(.*\)-\([0-9]*\).tar.gz$/\1/' )
  RELEASE_TIMESTAMP=$( echo ${RELEASE_TAR_GZ_FILE_NAME} | sed -e 's/^\(.*\)-\([0-9]*\).tar.gz$/\2/' )
  RELEASE_FULL_NAME="${RELEASE_NAME}-${RELEASE_TIMESTAMP}"
  echo "Found release ${RELEASE_FULL_NAME} with name ${RELEASE_NAME} and time stamp ${RELEASE_TIMESTAMP}" >&2
  FOLDER=releases/${RELEASE_FULL_NAME}
  ssh trac@sapsailing.com mkdir -p ${FOLDER}
  scp ${RELEASE_FULL_NAME}.tar.gz trac@sapsailing.com:${FOLDER}
  scp release-notes.txt trac@sapsailing.com:${FOLDER}
  rm ${RELEASE_TAR_GZ_FILE_NAME} release-notes.txt
fi
