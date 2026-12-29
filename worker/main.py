"""Entrypoint for the TerBet 24/7 VPS Worker with graceful SIGTERM/SIGINT handling."""

from __future__ import annotations

import asyncio
import logging
import signal
import sys

from worker.config import WorkerEnvConfig
from worker.supervisor import WorkerSupervisor

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
    stream=sys.stdout,
)
# Prevent ably-pubsub-server from logging full WebSocket URLs containing ?key=<ABLY_API_KEY>
logging.getLogger("ably").setLevel(logging.WARNING)
logger = logging.getLogger(__name__)


async def _amain() -> None:
    env_cfg = WorkerEnvConfig.from_env()
    supervisor = WorkerSupervisor(env_cfg)
    loop = asyncio.get_running_loop()

    for sig in (signal.SIGTERM, signal.SIGINT):
        try:
            loop.add_signal_handler(sig, supervisor.request_stop)
        except NotImplementedError:
            pass

    logger.info("Starting TerBet VPS worker id=%s api=%s", env_cfg.worker_id, env_cfg.api_base_url)
    await supervisor.run_forever()
    logger.info("TerBet VPS worker stopped cleanly.")


def main() -> None:
    asyncio.run(_amain())


if __name__ == "__main__":
    main()
