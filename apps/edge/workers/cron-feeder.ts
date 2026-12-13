export default {
  async scheduled(controller: ScheduledController, env: CronFeederEnv, _ctx: ExecutionContext): Promise<void> {
    const row = await env.DB.prepare("SELECT 1 AS ok").first<{ ok: number }>();
    console.log(
      JSON.stringify({
        worker: "readmaxing-cron-feeder",
        event: "scheduled_stub",
        cron: controller.cron,
        dbOk: row?.ok === 1,
        maxInFlight: Number(env.MAX_IN_FLIGHT),
        dispatchBatchSize: Number(env.DISPATCH_BATCH_SIZE),
      }),
    );
  },
} satisfies ExportedHandler<CronFeederEnv>;
