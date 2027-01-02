import Keycloak from 'keycloak-js';
import { createContext, use, useEffect, useState } from 'react';

const KEYCLOAK_URL = import.meta.env.VITE_KEYCLOAK_URL ?? 'http://localhost:8180';
const REALM = 'swiftlogistics';

const keycloak = new Keycloak({ url: KEYCLOAK_URL, realm: REALM, clientId: 'customer-web' });

// Runs once, outside React. A visitor who comes back from the login page has a code in the address.
// For anyone else, a hidden frame asks Keycloak whether they are still logged in. Some browsers block that,
// so it must not get in the way of a login that has just happened.
const isBackFromLogin = /[#&]code=/.test(window.location.hash);
const checked = keycloak.init({
  pkceMethod: 'S256',
  checkLoginIframe: false, // a logout elsewhere is noticed when the token is next renewed
  messageReceiveTimeout: 3000,
  ...(!isBackFromLogin && {
    onLoad: 'check-sso',
    silentCheckSsoRedirectUri: `${window.location.origin}/silent-login.html`,
    silentCheckSsoFallback: false,
  }),
}).catch((error) => console.warn('Could not check for an earlier login:', error?.message ?? error));

const AuthContext = createContext(null);
export const useAuth = () => use(AuthContext);

/** Provides the visitor: undefined while that is still being checked, and null if they are not logged in. */
export function AuthProvider({ children }) {
  const [user, setUser] = useState(undefined);

  useEffect(() => {
    checked.then(() => setUser(currentUser()));
  }, []);

  return <AuthContext value={{ user }}>{children}</AuthContext>;
}

function currentUser() {
  const token = keycloak.tokenParsed;
  return keycloak.authenticated ? { name: token.name ?? token.preferred_username } : null;
}

const addressOf = (path) => window.location.origin + path;
export const logOut = () => keycloak.logout({ redirectUri: addressOf('/') });

export async function logIn(path) {
  await requireKeycloak();
  await keycloak.login({ redirectUri: addressOf(path) });
}

export async function signUp(path) {
  await requireKeycloak();
  await keycloak.register({ redirectUri: addressOf(path) });
}

// Keeps the visitor here with a message, instead of on the browser's own error page
async function requireKeycloak() {
  try {
    const response = await fetch(`${KEYCLOAK_URL}/realms/${REALM}/.well-known/openid-configuration`, {
      signal: AbortSignal.timeout(5000),
    });
    if (response.ok) {
      return;
    }
  } catch {
    // Falls through to the same message
  }
  throw new Error("Logging in isn't possible right now. Try again in a moment");
}

/** Returns a token that is valid for at least 30 more seconds. Sends the visitor to log in if that fails. */
export async function getToken() {
  try {
    await keycloak.updateToken(30);
    return keycloak.token;
  } catch {
    await logIn(window.location.pathname);
    throw new Error('Log in again to continue');
  }
}
