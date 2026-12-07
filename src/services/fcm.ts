import crypto from 'crypto';

interface ServiceAccount {
  project_id: string;
  client_email: string;
  private_key: string;
}

export interface FcmPayload {
  title?: string;
  body?: string;
  data?: Record<string, string>;
  highPriority?: boolean;
}

export interface FcmSender {
  isEnabled(): boolean;
  sendToToken(token: string, payload: FcmPayload): Promise<boolean>;
}

function base64UrlEncode(input: Buffer | string): string {
  const buf = typeof input === 'string' ? Buffer.from(input, 'utf8') : input;
  return buf
    .toString('base64')
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '');
}

/**
 * Lightweight Firebase Cloud Messaging (HTTP v1) client using Node's built-in
 * crypto + fetch so no heavy admin SDK is required.
 */
export class FcmService implements FcmSender {
  private readonly account: ServiceAccount | null;
  private cachedAccessToken: string | null = null;
  private tokenExpiresAtMs = 0;

  constructor(serviceAccountJson?: string | null) {
    this.account = FcmService.parseAccount(serviceAccountJson);
  }

  private static parseAccount(raw?: string | null): ServiceAccount | null {
    if (!raw || !raw.trim()) return null;
    try {
      const parsed = JSON.parse(raw) as Partial<ServiceAccount>;
      if (parsed.project_id && parsed.client_email && parsed.private_key) {
        return {
          project_id: parsed.project_id,
          client_email: parsed.client_email,
          private_key: parsed.private_key.replace(/\\n/g, '\n'),
        };
      }
    } catch {
      console.warn('Invalid FIREBASE_SERVICE_ACCOUNT_JSON; FCM push disabled.');
    }
    return null;
  }

  isEnabled(): boolean {
    return this.account !== null;
  }

  async sendToToken(token: string, payload: FcmPayload): Promise<boolean> {
    if (!this.account || !token.trim()) return false;

    try {
      const accessToken = await this.getAccessToken(this.account);
      const url = `https://fcm.googleapis.com/v1/projects/${this.account.project_id}/messages:send`;

      const message: Record<string, unknown> = {
        token,
        data: payload.data ?? {},
        android: {
          priority: payload.highPriority ? 'HIGH' : 'NORMAL',
        },
      };

      if (payload.title || payload.body) {
        message.notification = {
          title: payload.title ?? 'Patra',
          body: payload.body ?? '',
        };
      }

      const res = await fetch(url, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${accessToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ message }),
      });

      return res.ok;
    } catch {
      return false;
    }
  }

  private async getAccessToken(account: ServiceAccount): Promise<string> {
    const nowMs = Date.now();
    if (this.cachedAccessToken && nowMs < this.tokenExpiresAtMs - 60_000) {
      return this.cachedAccessToken;
    }

    const iat = Math.floor(nowMs / 1000);
    const exp = iat + 3600;
    const header = base64UrlEncode(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
    const claims = base64UrlEncode(
      JSON.stringify({
        iss: account.client_email,
        scope: 'https://www.googleapis.com/auth/firebase.messaging',
        aud: 'https://oauth2.googleapis.com/token',
        iat,
        exp,
      })
    );

    const unsignedJwt = `${header}.${claims}`;
    const signer = crypto.createSign('RSA-SHA256');
    signer.update(unsignedJwt);
    const signature = base64UrlEncode(signer.sign(account.private_key));
    const assertion = `${unsignedJwt}.${signature}`;

    const res = await fetch('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion,
      }),
    });

    if (!res.ok) {
      throw new Error(`Google OAuth token exchange failed (${res.status})`);
    }

    const json = (await res.json()) as { access_token: string; expires_in?: number };
    this.cachedAccessToken = json.access_token;
    this.tokenExpiresAtMs = nowMs + (json.expires_in ?? 3600) * 1000;
    return json.access_token;
  }
}
