import { getSetupStatus } from "../../../../../lib/auth/setupStatus";

export async function GET() {
  const result = await getSetupStatus();
  if (!result.ok) {
    return Response.json(
      { success: false, message: result.message },
      {
        status: result.httpStatus,
        headers: { "Cache-Control": "no-store" },
      },
    );
  }

  return Response.json(result.status, {
    headers: { "Cache-Control": "no-store" },
  });
}
