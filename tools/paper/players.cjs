'use strict'

// Called by check-paper.py against its own disposable loopback server.
const assert = require('node:assert/strict')
const { writeFileSync } = require('node:fs')
const { setTimeout: sleep } = require('node:timers/promises')
const mineflayer = require('mineflayer')

const [, , port, version, player, backup] = process.argv
const clients = new Set()
let failure

async function until (test, label, timeout = 6000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (failure) throw failure
    if (test()) return
    await sleep(50)
  }
  throw new Error('Timed out waiting for ' + label)
}

async function join (name) {
  const bot = mineflayer.createBot({
    host: '127.0.0.1', port: Number(port), version, username: name, auth: 'offline', hideErrors: true
  })
  clients.add(bot)
  const messages = []
  const seats = new Set()
  let ready = false
  bot.once('spawn', () => { ready = true })
  bot.on('error', error => { failure = error })
  bot.on('end', reason => {
    if (clients.has(bot)) failure = new Error(name + ' disconnected unexpectedly: ' + reason)
  })
  bot.on('messagestr', text => messages.push(text))
  bot.on('mount', () => {
    if (bot.vehicle) seats.add(bot.vehicle.id)
  })
  // Mineflayer 4.39 listens on the protocol client, but the bot emits entityGone.
  // Some Paper versions remove the seat without a separate detach packet.
  bot.on('entityGone', entity => {
    if (entity && bot.vehicle?.id === entity.id) {
      bot.vehicle = null
      bot.emit('dismount', entity)
    }
  })
  await until(() => ready, name + ' to spawn', 30000)
  return { bot, messages, seats }
}

async function expect (client, pattern, action) {
  const start = action ? client.messages.length : 0
  if (action) client.bot.chat(action)
  await until(() => client.messages.slice(start).some(text => pattern.test(text)), String(pattern))
}

async function play () {
  const observer = await join('FreeTester')
  const linked = await join(player)
  const position = () => observer.bot.players[player]?.entity?.position
  await expect(linked, /(?:Discord bot offline|bot connection failed)/i)
  await until(() => position() && linked.seats.size, 'the observer to see the seated player')
  await sleep(1000)
  // Legacy servers can replace the initial seat during the spawn teleport.
  // Once spawn has settled, movement must leave that same seat in place.
  const seated = linked.bot.vehicle?.id
  assert.ok(seated, 'Missing seat after spawn')
  const mountsBeforeWalk = linked.seats.size
  const before = position().clone()
  linked.bot.setControlState('forward', true)
  await sleep(2000)
  linked.bot.clearControlStates()
  await sleep(500)
  const moved = before.distanceTo(position())
  assert.ok(moved < 0.5, 'A waiting player moved ' + moved + ' blocks')
  await expect(linked, /verify your login first to use the chat/i, 'beforeCheck')
  await expect(linked, /verify your login first to use a command/i, '/discord2fa status')
  await expect(linked, /invalid code.*4/i, '/auth WRONGCODE9')
  assert.ok(!observer.messages.some(text => text.includes('beforeCheck')), 'Held chat was visible')
  assert.equal(linked.bot.vehicle?.id, seated, 'The player lost the original seat during the hold')
  assert.equal(linked.seats.size, mountsBeforeWalk, 'The server replaced the seat during the hold')
  console.log('PASS  Held player stayed within ' + moved.toFixed(2) + ' blocks on one seat. Chat and commands blocked.')

  await sleep(1300) // The server rate-limits consecutive code submissions.
  await expect(linked, /(?:signed in with|used) a backup code/i, '/auth ' + backup)
  await expect(linked, /Discord: enabled/i, '/discord2fa status')
  linked.bot.chat('afterCheck')
  await expect(observer, /afterCheck/)
  await until(() => !linked.bot.vehicle && position(), 'the verified player to dismount')
  // Mineflayer suspends physics on mount until the next server position packet.
  let ticking = false
  linked.bot.once('physicsTick', () => { ticking = true })
  await sleep(350)
  if (!ticking) {
    console.log('INFO  Requesting a same-position update to resume Mineflayer physics.')
    writeFileSync('resume-physics', '', { flag: 'wx' })
    await until(() => ticking, 'Mineflayer physics to resume')
    await sleep(500)
  }
  const released = position().clone()
  linked.bot.setControlState('forward', true)
  await until(() => position() && released.distanceTo(position()) > 2, 'the observer to see the verified player walk')
  linked.bot.clearControlStates()
  console.log('PASS  Backup code restored walking, chat and commands.')

  clients.delete(linked.bot)
  linked.bot.quit()
  await until(() => !position(), 'the player to leave')
  await sleep(1500)
  const reconnect = await join(player)
  await expect(reconnect, /(?:Discord bot offline|bot connection failed)/i)
  await expect(reconnect, /invalid code/i, '/auth ' + backup)
  await expect(reconnect, /verify your login first to use a command/i, '/discord2fa status')
  console.log('PASS  Rejoining required verification and the spent backup code was refused.')
}

play().catch(error => {
  console.error(error)
  process.exitCode = 1
}).finally(() => {
  for (const bot of clients) bot.quit()
})
