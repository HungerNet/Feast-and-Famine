'''Cross-language check used by ci/boot_test.py: serves HungerNet Bot's real webhook app
(HungerCore WebhookServer + Feast and Famine handlers) on 127.0.0.1:18765 with a fake Discord
channel, waits for one faf_state_changed delivery (token "cross-secret", faf_id "smp"), prints
the resulting embed and exits. Run it with a Python that has HungerNet Bot installed.'''
import asyncio
import sys
from types import SimpleNamespace

import discord

from hungernetbot.database import GuildSettings
from hungernetbot.feastandfamine import parseFeastAndFamineConfig
from hungernetbot.webhooks import createBridgeWebhook


class Channel(discord.abc.Messageable):
    def __init__(self):
        self.sent = []
        self.event = asyncio.Event()

    async def _get_channel(self):
        return self

    async def send(self, content=None, **kwargs):
        self.sent.append({'content': content, **kwargs})
        self.event.set()


class Database:
    async def listServerFafChannels(self, bot_id):
        return [{'guild_id': 1, 'channel_id': 10}] if bot_id == 'smp' else []

    async def getGuildSettings(self, guild_id):
        return GuildSettings(guild_id)


async def main():
    channel = Channel()
    server = SimpleNamespace(name='smp', bot_id='smp', display_name='SMP', oxide_id=None, faf_id='smp')
    settings = SimpleNamespace(webhook_port=18765, webhook_host='127.0.0.1', bridge_webhook_token='cross-secret',
                               servers=[server], feast_and_famine=parseFeastAndFamineConfig({'enabled': True}))
    bot = SimpleNamespace(settings=settings, database=Database(), get_channel=lambda cid: channel if cid == 10 else None)
    webhook = createBridgeWebhook(bot)
    task = asyncio.create_task(webhook.start())
    print('READY', flush=True)
    try:
        await asyncio.wait_for(channel.event.wait(), timeout=240)
    except asyncio.TimeoutError:
        print('TIMEOUT: no delivery', flush=True)
        await webhook.stop()
        await task
        return 1
    embed = channel.sent[0]['embed']
    print('EMBED_TITLE', embed.title, flush=True)
    for field in embed.fields:
        print('FIELD', field.name, '=', field.value.replace('\n', ' | '), flush=True)
    await webhook.stop()
    await task
    return 0


sys.exit(asyncio.run(main()))
