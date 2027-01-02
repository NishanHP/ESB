"""Checks the access tokens that Keycloak issues."""
import os

import jwt
from fastapi import HTTPException, Request

ISSUER = os.getenv("OIDC_ISSUER", "http://localhost:8180/realms/swiftlogistics")
JWKS_URL = os.getenv("OIDC_JWKS_URL", f"{ISSUER}/protocol/openid-connect/certs")
AUDIENCE = "cms"

# The public keys are kept for a day, so tokens can be checked while Keycloak is down.
# A token signed with an unknown key makes the client fetch them again.
keys = jwt.PyJWKClient(JWKS_URL, lifespan=24 * 60 * 60, timeout=3)


def require_role(role):
    """Returns a dependency that lets a request through only with a valid token that has the role."""

    def check(request: Request):
        scheme, _, token = request.headers.get("Authorization", "").partition(" ")
        if scheme.lower() != "bearer" or not token:
            raise unauthorized("a bearer token is required")
        try:
            claims = jwt.decode(
                token, keys.get_signing_key_from_jwt(token).key, algorithms=["RS256"],
                audience=AUDIENCE, issuer=ISSUER, options={"require": ["exp", "iss", "aud"]})
        except jwt.PyJWKClientConnectionError as e:
            raise HTTPException(status_code=503, detail="can't get the keys to check the token") from e
        except jwt.PyJWTError as e:
            raise unauthorized("invalid token") from e

        if role not in claims.get("resource_access", {}).get(AUDIENCE, {}).get("roles", []):
            raise HTTPException(status_code=403, detail=f"the {role} role is required")
        return claims

    return check


def unauthorized(reason):
    return HTTPException(status_code=401, detail=reason, headers={"WWW-Authenticate": "Bearer"})
