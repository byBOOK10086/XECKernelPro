import asyncio
import os
import sys
from telethon import TelegramClient
import json

# API credentials are supplied by the calling workflow/environment; never commit
# them to the repository or bake them into scripts.
try:
    API_ID = int(os.environ["TELEGRAM_API_ID"])
    API_HASH = os.environ["TELEGRAM_API_HASH"]
except (KeyError, ValueError) as error:
    raise SystemExit(
        "TELEGRAM_API_ID and TELEGRAM_API_HASH environment variables are required"
    ) from error


BOT_TOKEN = os.environ.get("BOT_TOKEN")
CHAT_ID = os.environ.get("CHAT_ID")
MESSAGE_THREAD_ID = os.environ.get("MESSAGE_THREAD_ID")
TITLE = os.environ.get("TITLE")
VERSION = os.environ.get("VERSION")
BRANCH = os.environ.get("BRANCH")
RUN_URL = os.environ.get("RUN_URL")

GITHUB_EVENT = json.loads(os.environ.get("GITHUB_EVENT"))

if 'commits' in GITHUB_EVENT:
    commits = GITHUB_EVENT['commits']
    commit_message = ''
    i = len(commits)
    for commit in commits[::-1]:
        msg_line = commit['message'].split('\n')
        msg = msg_line[0].strip()
        if len(msg_line) > 1:
            msg += ' [..]'
        if len(msg) > 100:
            msg = msg[:97] + '...'
        author = commit.get('author') or {}
        msg += ' by ' + (author.get('username') or author.get('name') or '?')
        if len(msg) + 1 + len(commit_message) > 600:
            commit_message = f'(other {i} commits)\n{commit_message}'
            break
        else:
            commit_message = f'{msg}\n{commit_message}'
        i -= 1
    commit_message = f'```\n{commit_message.strip()}\n```'
elif 'head_commit' in GITHUB_EVENT:
    msg = (GITHUB_EVENT.get("head_commit") or {}).get("message") or ""
    if len(msg) > 256:
        msg = msg[:253] + '...'
    commit_message = f'```\n{msg.strip()}\n```\n'
else:
    commit_message = ''

if 'compare' in GITHUB_EVENT:
    commit_url = GITHUB_EVENT['compare']
    commit_line = '[Compare](' + commit_url + ')\n'
elif 'head_commit' in GITHUB_EVENT:
    commit_url = GITHUB_EVENT['head_commit']['url']
    commit_line = '[Commit](' + commit_url + ')\n'
else:
    commit_line = ''


MSG_TEMPLATE = """
**{title}**
Branch: {branch}
#ci_{version}
{commit_message}{commit_url}[Workflow run]({run_url})
""".strip()


def get_caption():
    msg = MSG_TEMPLATE.format(
        title=TITLE,
        branch=BRANCH,
        version=VERSION,
        commit_message=commit_message,
        commit_url=commit_line,
        run_url=RUN_URL,
    )
    if len(msg) > 1024:
        # Telegram caps captions at 1024 characters. Keep the head of the message and
        # append the compare line so the truncation still points at the change; the
        # previous version assigned an undefined name here and raised after truncation.
        keep = max(0, 1024 - len(commit_line) - 4)
        msg = msg[:keep].rstrip() + '\n…\n' + commit_line
    if BRANCH == "dev":
        msg += "\n⚠️⚠️**DEV VERSION, PLEASE BACKUP BEFORE INSTALLATION**⚠️⚠️"
        msg += "\n⚠️⚠️**测试版，安装前请备份**⚠️⚠️"
    return msg


def check_environ():
    global CHAT_ID, MESSAGE_THREAD_ID
    if BOT_TOKEN is None:
        print("[-] Invalid BOT_TOKEN")
        exit(1)
    if CHAT_ID is None:
        print("[-] Invalid CHAT_ID")
        exit(1)
    else:
        try:
            CHAT_ID = int(CHAT_ID)
        except:
            pass
    if RUN_URL is None:
        print("[-] Invalid RUN_URL")
        exit(1)
    if TITLE is None:
        print("[-] Invalid TITLE")
        exit(1)
    if VERSION is None:
        print("[-] Invalid VERSION")
        exit(1)
    if BRANCH is None:
        print("[-] Invalid BRANCH")
        exit(1)
    if MESSAGE_THREAD_ID is not None and MESSAGE_THREAD_ID != "":
        try:
            MESSAGE_THREAD_ID = int(MESSAGE_THREAD_ID)
        except:
            print("[-] Invaild MESSAGE_THREAD_ID")
            exit(1)
    else:
        MESSAGE_THREAD_ID = None


async def main():
    print("[+] Uploading to telegram")
    check_environ()
    files = sys.argv[1:]
    print("[+] Files:", files)
    if len(files) <= 0:
        print("[-] No files to upload")
        exit(1)
    print("[+] Logging in Telegram with bot")
    script_dir = os.path.dirname(os.path.abspath(sys.argv[0]))
    session_dir = os.path.join(script_dir, "ksubot")
    async with await TelegramClient(session=session_dir, api_id=API_ID, api_hash=API_HASH).start(bot_token=BOT_TOKEN) as bot:
        caption = [""] * len(files)
        caption[-1] = get_caption()
        print("[+] Caption: ")
        print("---")
        print(caption)
        print("---")
        print("[+] Sending")
        await bot.send_file(entity=CHAT_ID, file=files, caption=caption, reply_to=MESSAGE_THREAD_ID, parse_mode="markdown")
        print("[+] Done!")

if __name__ == "__main__":
    try:
        asyncio.run(main())
    except Exception as e:
        # Printing and exiting 0 made a failed notification look like a successful
        # step. Surface it on stderr and fail the step instead.
        print(f"[-] An error occurred: {e}", file=sys.stderr)
        raise SystemExit(1)
