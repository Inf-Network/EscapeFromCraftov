// A private, short-lived PostgreSQL cluster. Never use an inherited PGHOST, service or database.
const fs = require('node:fs')
const path = require('node:path')
const { randomBytes } = require('node:crypto')
const { execFileSync } = require('node:child_process')
const assert = require('node:assert/strict')

module.exports = function temporaryPg (run, port) {
  const data = path.join(run, 'pg-data')
  const log = path.join(run, 'postgres.log')
  const file = path.join(run, 'pg-password')
  const password = randomBytes(32).toString('hex')
  const options = { cwd: run, encoding: 'utf8', timeout: 45000, env: {
    PATH: process.env.PATH, HOME: run, TMPDIR: run, LC_ALL: 'C', PGCONNECT_TIMEOUT: '3', PGSSLMODE: 'disable'
  } }
  const pg = (bin, ...args) => execFileSync(bin, args, options).trim()
  const sql = (query, db = 'postgres') => execFileSync('psql', ['-X', '-w', '-h', '127.0.0.1', '-p', String(port),
    '-U', 'probe_owner', '-d', db, '-At', '-v', 'ON_ERROR_STOP=1', '-c', query], {
    ...options, env: { ...options.env, PGPASSWORD: password }
  }).trim()
  function stop () {
    if (fs.existsSync(path.join(data, 'postmaster.pid'))) pg('pg_ctl', '-D', data, '-m', 'fast', '-w', 'stop')
    fs.rmSync(data, { recursive: true, force: true })
  }
  try {
    fs.writeFileSync(file, password + '\n', { flag: 'wx', mode: 0o600 })
    pg('initdb', '-D', data, '-U', 'probe_owner', '--pwfile=' + file, '--auth=scram-sha-256', '-E', 'UTF8', '--no-locale')
    fs.appendFileSync(path.join(data, 'postgresql.conf'), `\nlisten_addresses = '127.0.0.1'\nport = ${port}\nunix_socket_directories = ''\n`)
    pg('pg_ctl', '-D', data, '-l', log, '-w', 'start')
    assert.equal(sql('SHOW data_directory'), data)
    sql('CREATE DATABASE craftov_probe')
    console.log('PASS temporary PostgreSQL', sql('SHOW server_version'), 'on 127.0.0.1:' + port)
    return {
      password,
      stop,
      accounts: () => sql('SELECT count(*) FROM ua_accounts', 'craftov_probe'),
      tables: () => sql("SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1",
        'craftov_probe').split('\n').filter(Boolean)
    }
  } catch (error) {
    stop()
    throw error
  } finally {
    fs.rmSync(file, { force: true })
  }
}
