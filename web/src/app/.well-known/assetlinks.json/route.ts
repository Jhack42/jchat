const packageName = "com.example.jchat";
const fingerprintPattern = /^(?:[A-F0-9]{2}:){31}[A-F0-9]{2}$/i;

export async function GET() {
  const fingerprints = (process.env.ANDROID_APP_LINK_SHA256_CERT_FINGERPRINTS ?? "")
    .split(",")
    .map((fingerprint) => fingerprint.trim())
    .filter(Boolean);

  if (fingerprints.length === 0) {
    return Response.json(
      { message: "Falta configurar la huella de firma Android para App Links." },
      { status: 503, headers: { "Cache-Control": "no-store" } },
    );
  }

  if (fingerprints.some((fingerprint) => !fingerprintPattern.test(fingerprint))) {
    return Response.json(
      { message: "La huella de firma Android configurada no es válida." },
      { status: 500, headers: { "Cache-Control": "no-store" } },
    );
  }

  return Response.json(
    [
      {
        relation: ["delegate_permission/common.handle_all_urls"],
        target: {
          namespace: "android_app",
          package_name: packageName,
          sha256_cert_fingerprints: fingerprints,
        },
      },
    ],
    { headers: { "Cache-Control": "public, max-age=3600" } },
  );
}
