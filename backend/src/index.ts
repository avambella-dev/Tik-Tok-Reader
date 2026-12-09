/**
 * Tik Tok Reader Membership API.
 *
 * This Worker is deliberately isolated from the TikTok LIVE event pipeline.
 * Do not add LIVE comments, gifts, likes, cookies, or TTS payloads here.
 *
 * Authentication and business routes are intentionally not exposed until
 * OAuth, device binding, request signing, rate limiting, and audit controls
 * are implemented together.
 */

interface ApiErrorBody {
  error: {
    code: string;
    message: string;
  };
}

function jsonResponse(
  body: unknown,
  status: number,
  requestId: string,
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      "referrer-policy": "no-referrer",
      "cross-origin-resource-policy": "same-origin",
      "x-request-id": requestId,
    },
  });
}

function createRequestId(): string {
  return crypto.randomUUID();
}

function errorBody(code: string, message: string): ApiErrorBody {
  return { error: { code, message } };
}

export default {
  async fetch(request: Request): Promise<Response> {
    const requestId = createRequestId();
    const url = new URL(request.url);

    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse(
        {
          service: "tik-tok-reader-membership-api",
          status: "ok",
          requestId,
        },
        200,
        requestId,
      );
    }

    if (url.pathname.startsWith("/v1/")) {
      return jsonResponse(
        errorBody(
          "NOT_IMPLEMENTED",
          "Este endpoint aún no está habilitado.",
        ),
        501,
        requestId,
      );
    }

    return jsonResponse(
      errorBody("NOT_FOUND", "Ruta no encontrada."),
      404,
      requestId,
    );
  },
};
