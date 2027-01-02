import { createRemoteJWKSet, errors, jwtVerify } from 'jose';

const AUDIENCE = 'order-api';
const ROLE = 'customer';

/** Lets a request through only with a valid Keycloak token that has the customer role. */
export function requireCustomer({ issuer, jwksUrl }) {
  // The public keys are kept for a day, so customers stay logged in while Keycloak is down.
  // A token signed with an unknown key makes it fetch them again.
  const keys = createRemoteJWKSet(new URL(jwksUrl), { cacheMaxAge: 24 * 60 * 60 * 1000, timeoutDuration: 3000 });

  return async (req, res, next) => {
    const [scheme, token] = (req.get('authorization') ?? '').split(' ');
    if (scheme.toLowerCase() !== 'bearer' || !token) {
      return refuse(res, 401, 'Log in first');
    }

    let claims;
    try {
      ({ payload: claims } = await jwtVerify(token, keys, {
        issuer, audience: AUDIENCE, algorithms: ['RS256'], requiredClaims: ['exp', 'sub'],
      }));
    } catch (error) {
      if (!isTokenProblem(error)) {
        console.error('Could not get the keys to check a token:', error.message);
        return refuse(res, 503, 'Login can not be checked right now');
      }
      return refuse(res, 401, 'The login is not valid or has expired');
    }

    if (!claims.resource_access?.[AUDIENCE]?.roles?.includes(ROLE)) {
      return refuse(res, 403, 'Only customers can do this');
    }
    req.customerId = claims.sub;
    next();
  };
}

// Anything else means that the keys could not be fetched
function isTokenProblem(error) {
  return error instanceof errors.JOSEError
    && error.code !== 'ERR_JOSE_GENERIC' && error.code !== 'ERR_JWKS_TIMEOUT' && error.code !== 'ERR_JWKS_INVALID';
}

function refuse(res, status, error) {
  if (status === 401) {
    res.set('WWW-Authenticate', 'Bearer');
  }
  res.status(status).json({ error });
}
