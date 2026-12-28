'''Cross-language check used by ci/boot_test.py.

Serves HungerNet Bot's real webhook app (HungerCore WebhookServer + the Feast and Famine handlers,
payload schema 3) on 127.0.0.1 (port: first argument, 18765 without one) with a fake Discord channel and database (token
"cross-secret", faf_id "smp"). It waits until it has posted one embed of each kind the boot test
provokes (a state change, a tier change and a transition warning), prints every embed and the
world the bot stored, and exits. Run it with a Python that has HungerNet Bot installed.

Output lines: READY, then per embed "EMBED <kind> <title>" and "FIELD <name> = <value>", then
"WORLD <stored record>" and DONE (or TIMEOUT with what was missing).'''
import asyncio
import re
import sys
from types import SimpleNamespace

import discord

from hungernetbot.database import GuildSettings
from hungernetbot.feastandfamine import parseFeastAndFamineConfig
from hungernetbot.webhooks import createBridgeWebhook

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 18765
WANTED = ('state', 'tier', 'warning')
# Tier posts and warnings are off by default in config.yaml; this run turns them on.
NOTIFY = {'state-changes': True, 'tier-changes': True, 'warnings': True}


def kindOf(title):
    if 'A change is coming' in title:
        return 'warning'
    if 'webhook received' in title:
        return 'test'
    if re.search(r' on [^:]+: ', title):   # ':clock_blue: Plenty on SMP: Waning'
        return 'tier'
    return 'state'


class Channel(discord.abc.Messageable):
    def __init__(self):
        self.sent = []
        self.changed = asyncio.Event()

    async def _get_channel(self):
        return self

    async def send(self, content=None, **kwargs):
        self.sent.append({'content': content, **kwargs})
        self.changed.set()

    def kinds(self):
        return {kindOf(m['embed'].title) for m in self.sent if m.get('embed') is not None}


class Database:
    def __init__(self):
        self.world = None

    async def listServerFafChannels(self, bot_id):
        return [{'guild_id': 1, 'channel_id': 10}] if bot_id == 'smp' else []

    async def getGuildSettings(self, guild_id):
        return GuildSettings(guild_id)

    async def setFafWorld(self, bot_id, world, event=None, updated_at=None):
        self.world = {'bot_id': bot_id, 'event': event, **world}


async def main():
    channel = Channel()
    database = Database()
    server = SimpleNamespace(name='smp', bot_id='smp', display_name='SMP', oxide_id=None, faf_id='smp')
    settings = SimpleNamespace(webhook_port=PORT, webhook_host='127.0.0.1', bridge_webhook_token='cross-secret',
                               servers=[server], feast_and_famine=parseFeastAndFamineConfig({'enabled': True, 'notify': NOTIFY}))
    bot = SimpleNamespace(settings=settings, database=database,
                          get_channel=lambda cid: channel if cid == 10 else None)
    webhook = createBridgeWebhook(bot)
    task = asyncio.create_task(webhook.start())
    print('READY', flush=True)

    loop = asyncio.get_running_loop()
    deadline = loop.time() + 300
    code = 0
    while not set(WANTED) <= channel.kinds():
        remaining = deadline - loop.time()
        if remaining <= 0:
            print('TIMEOUT: missing ' + ', '.join(k for k in WANTED if k not in channel.kinds()), flush=True)
            code = 1
            break
        channel.changed.clear()
        try:
            await asyncio.wait_for(channel.changed.wait(), timeout=remaining)
        except asyncio.TimeoutError:
            pass

    for message in channel.sent:
        embed = message.get('embed')
        if embed is None:
            continue
        print('EMBED', kindOf(embed.title), embed.title, flush=True)
        if embed.description:
            print('DESCRIPTION', embed.description.replace('\n', ' | '), flush=True)
        for field in embed.fields:
            print('FIELD', field.name, '=', field.value.replace('\n', ' | '), flush=True)
    print('WORLD', database.world, flush=True)
    print('DONE', flush=True)
    await webhook.stop()
    await task
    return code


sys.exit(asyncio.run(main()))
