"""Run after docker compose up. Only the Python 3 standard library is needed."""
import json
import sys
import socket
import secrets
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from concurrent.futures import ThreadPoolExecutor

user = secrets.randbelow(10**14) + 1

def call(path, body=None, code=200, uid=user):
    req = Request('http://127.0.0.1:8080/' + path,
                  data=None if body is None else json.dumps(body).encode(),
                  headers={'user_id': str(uid), 'Content-Type': 'application/json'})
    try:
        response = urlopen(req, timeout=10)
    except HTTPError as error:
        response = error
    with response:
        data = json.load(response)
        assert response.code == code, (path, response.code, data)
        return data

def order(amount, uid=user):
    return call('orders', {'amount': amount, 'description': 'Книга'}, 202, uid)['id']

def wait_for(order_id, uid=user):
    for _ in range(200):
        result = call('orders/' + order_id, uid=uid)['status']
        if result != 'NEW':
            return result
        time.sleep(.1)
    raise TimeoutError(order_id)

assert call('accounts', {}, 201)['balance'] == 0
call('accounts', {}, 409)
call('accounts/top-up', {'amount': -1}, 400)
call('orders', {'amount': 1.5, 'description': 'x'}, 400)
assert wait_for(order(50, user+1), user+1) == 'CANCELLED'
assert call('accounts/top-up', {'amount': 1000})['balance'] == 1000
first = order(300)
assert wait_for(first) == 'FINISHED'
call('orders/' + first, code=404, uid=user+1)
assert wait_for(order(701)) == 'CANCELLED'
assert call('accounts/balance')['balance'] == 700
print('API, ownership and payment outcomes OK')

def operation(i):
    if i % 2:
        return order(100)
    call('accounts/top-up', {'amount': 10})

with ThreadPoolExecutor(12) as pool:
    ids = [i for i in pool.map(operation, range(40)) if i]
    states = list(pool.map(wait_for, ids))
paid = states.count('FINISHED')
assert 7 <= paid <= 9 and states.count('CANCELLED') == 20 - paid, states
assert call('accounts/balance')['balance'] == 900 - 100 * paid
assert len(call('orders')) == 22
print('20 top-ups + 20 orders OK')

if '--duplicates' in sys.argv:
    # Each SEND creates a new broker message with the same business key.
    call('accounts/top-up', {'amount': 2000})
    before = call('accounts/balance')['balance']
    with socket.create_connection(('127.0.0.1', 61613), 5) as sock:
        def frame(text):
            sock.sendall(text.encode() + b'\x00')
            reply = b''
            while b'\x00' not in reply:
                part = sock.recv(4096)
                if not part:
                    raise ConnectionError('STOMP closed')
                reply += part
            return reply.strip()

        assert b'CONNECTED' in frame('CONNECT\naccept-version:1.2\nhost:localhost\n\n')
        for i in range(3):
            msg = json.dumps({'order_id': first, 'user_id': user, 'amount': 300})
            assert b'RECEIPT' in frame(f'SEND\ndestination:/queue/payment.requests\npersistent:true\nreceipt:{i}\n\n{msg}')
    # A subsequent order in the same FIFO queue must still go through.
    assert wait_for(order(1)) == 'FINISHED'
    assert call('accounts/balance')['balance'] == before - 1
    print('Three replays of a paid order OK')
