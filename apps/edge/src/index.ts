export default {
	async fetch(request: Request, env: Env, _ctx: ExecutionContext): Promise<Response> {
		const url = new URL(request.url);

		if (request.method === "GET" && url.pathname === "/health") {
			const row = await env.DB.prepare("SELECT 1 AS ok").first<{ ok: number }>();
			return Response.json({
				ok: row?.ok === 1,
				service: "readmaxing-edge",
			});
		}

		return Response.json(
			{
				error: "Not Found",
				path: url.pathname,
			},
			{ status: 404 },
		);
	},
} satisfies ExportedHandler<Env>;
