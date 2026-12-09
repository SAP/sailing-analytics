#!/usr/bin/env python3
"""Derive region-specific SES SMTP credentials from a permanent IAM access key.

Reference: https://docs.aws.amazon.com/ses/latest/dg/smtp-credentials.html
Requires only the Python 3 standard library.

The derived SMTP password is written to a file with 0600 permissions rather than
printed to stdout, so it does not end up in terminal scrollback, shell history, or
CI logs. The non-sensitive username and region are still shown on stdout.
"""

import argparse
import base64
import getpass
import hashlib
import hmac
import os
import sys

DEFAULT_PASSWORD_FILE = "ses-smtp-password.txt"


def smtp_password(secret_access_key, region):
    """Apply AWS's version-4 SES SMTP password derivation."""
    key = ("AWS4" + secret_access_key).encode("utf-8")
    for message in ("11111111", region, "ses", "aws4_request", "SendRawEmail"):
        key = hmac.new(key, message.encode("utf-8"), hashlib.sha256).digest()
    return base64.b64encode(b"\x04" + key).decode("ascii")


def write_password(path, password):
    """Write the password to path, creating it with 0600 permissions.

    Refuses to overwrite an existing file (O_EXCL) to avoid clobbering a secret
    or following a pre-placed symlink; chmod enforces 0600 regardless of umask.
    """
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        os.chmod(path, 0o600)
        with os.fdopen(fd, "w") as handle:
            handle.write(password + "\n")
    except Exception:
        os.close(fd)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument(
        "-f",
        "--file",
        dest="password_file",
        default=DEFAULT_PASSWORD_FILE,
        help=f"path of the file to write the SMTP password to (default: {DEFAULT_PASSWORD_FILE})",
    )
    args = parser.parse_args()
    status = 0
    try:
        access_key_id = input("AWS access key ID: ").strip()
        secret_access_key = getpass.getpass("AWS secret access key (not an SMTP password): ").strip()
        region = input("AWS region of your SES SMTP endpoint (e.g. eu-central-1): ").strip()
        if not access_key_id or not secret_access_key or not region:
            raise ValueError("Access key ID, secret access key, and region are required.")
        write_password(args.password_file, smtp_password(secret_access_key, region))
        print(f"Region: {region}")
        print(f"SMTP username: {access_key_id}")
        print(f"SMTP password written to {args.password_file} (mode 0600).")
    except FileExistsError:
        print(
            f"Error: {args.password_file} already exists; remove it or choose another path with -f.",
            file=sys.stderr,
        )
        status = 1
    except OSError as error:
        print(f"Error writing {args.password_file}: {error}", file=sys.stderr)
        status = 1
    except (EOFError, KeyboardInterrupt):
        print("\nCancelled.", file=sys.stderr)
        status = 1
    except ValueError as error:
        print(f"Error: {error}", file=sys.stderr)
        status = 1
    return status


if __name__ == "__main__":
    sys.exit(main())
