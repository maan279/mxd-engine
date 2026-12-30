"""Tries every part of the workbench. Prints PASS or FAIL for each. Needs no paid key."""
import asyncio, os, pathlib, subprocess, sys, traceback

bad = 0


def check(name):
    def run(f):
        global bad
        try:
            r = f()
            if asyncio.iscoroutine(r):
                r = asyncio.run(r)
            print(f"PASS {name}: {r}", flush=True)
        except BaseException as e:
            bad += 1
            print(f"FAIL {name}: {type(e).__name__}: {str(e)[:300]}", flush=True)
            if "-v" in sys.argv:
                traceback.print_exc()
    return run


def model():
    from langchain_openai import ChatOpenAI
    return ChatOpenAI(model="test", base_url=os.environ["LITELLM_URL"], api_key=os.environ["LITELLM_KEY"])


@check("Agent SDK and its CLI")
def _():
    import claude_agent_sdk as sdk
    cli = next(pathlib.Path(sdk.__file__).parent.rglob("claude"))
    return sdk.__version__ + ", CLI " + subprocess.run([cli, "--version"], capture_output=True, text=True, check=True, timeout=60).stdout.strip()


@check("LiteLLM routes a request")
def _():
    return model().invoke("hi").content


@check("LangGraph agent, remembered in PostgreSQL")
def _():
    from langgraph.checkpoint.postgres import PostgresSaver
    from langgraph.graph import END, START, MessagesState, StateGraph
    g = StateGraph(MessagesState)
    g.add_node("ask", lambda s: {"messages": [model().invoke(s["messages"])]})
    g.add_edge(START, "ask")
    g.add_edge("ask", END)
    thread = {"configurable": {"thread_id": os.urandom(4).hex()}}
    for _ in range(2):  # a new connection each time, so the memory really comes from the database
        with PostgresSaver.from_conn_string(os.environ["POSTGRES_URL"]) as db:
            db.setup()
            n = len(g.compile(checkpointer=db).invoke({"messages": [("user", "hi")]}, thread)["messages"])
    assert n == 4, n
    return f"{n} messages after two runs"


@check("Neo4j graph")
def _():
    from neo4j import GraphDatabase
    with GraphDatabase.driver(os.environ["NEO4J_URL"], auth=("neo4j", os.environ["NEO4J_PASSWORD"])) as d:
        d.execute_query("MERGE (a:Check {n: 1})-[:LEADS_TO]->(b:Check {n: 2})")
        r = d.execute_query("MATCH (:Check {n: 1})-[:LEADS_TO]->(b) RETURN b.n AS n").records[0]["n"]
        v = d.execute_query("CALL dbms.components() YIELD versions RETURN versions[0] AS v").records[0]["v"]
        d.execute_query("MATCH (c:Check) DETACH DELETE c")
    assert r == 2
    return v


@check("MCP server and client")
async def _():
    from mcp import ClientSession, StdioServerParameters
    from mcp.client.stdio import stdio_client
    server = "from mcp.server.mcpserver import MCPServer\nm = MCPServer('t')\n@m.tool()\ndef add(a: int, b: int) -> int: return a + b\nm.run()"
    async with stdio_client(StdioServerParameters(command=sys.executable, args=["-c", server])) as (r, w):
        async with ClientSession(r, w) as s:
            await s.initialize()
            return "a tool answered " + (await s.call_tool("add", {"a": 40, "b": 2})).content[0].text


@check("tmux keeps a session")
def _():
    t = lambda *a: subprocess.run(["tmux", *a], capture_output=True, text=True, check=True).stdout
    t("send-keys", "-t", "main", "echo still-$((40+2))", "Enter")
    for _ in range(30):
        if "still-42" in t("capture-pane", "-p", "-t", "main"):
            return "session 'main' answers"
        subprocess.run(["sleep", "0.2"])
    raise RuntimeError("no answer")


print("failures:", bad)
sys.exit(bad)
