from aiohttp import web
from database import db
from loguru import logger

from config import ELECTRON_ORIGIN


def is_browser_origin_allowed(origin):
    """Native clients do not send Origin. Browser clients must match the Electron app."""
    return (not origin) or origin == ELECTRON_ORIGIN


def apply_cors_headers(response, origin):
    if origin == ELECTRON_ORIGIN:
        response.headers['Access-Control-Allow-Origin'] = ELECTRON_ORIGIN
        response.headers['Vary'] = 'Origin'
        response.headers['Access-Control-Allow-Methods'] = 'GET, POST, PUT, DELETE, OPTIONS'
        response.headers['Access-Control-Allow-Headers'] = 'Content-Type, Authorization, Range'
        response.headers['Access-Control-Expose-Headers'] = 'Content-Length, Content-Range'
    return response


@web.middleware
async def is_admin_middleware(request, handler):
    user_uuid = request.query.get('user', None)
    logger.info(f"user_uuid={user_uuid}")
    if not user_uuid:
        return web.HTTPNotFound()
    user = db.get_user_by_uuid(user_uuid)
    logger.info(f"user={user}")
    if not user or not user.get('is_admin'):
        return web.HTTPNotFound()

    return await handler(request)


@web.middleware
async def is_user_middleware(request, handler):
    user_uuid = request.query.get('user', None)
    if not user_uuid:
        return web.HTTPNotFound()
    user = db.get_user_by_uuid(user_uuid)
    if not user:
        return web.HTTPNotFound()

    return await handler(request)


@web.middleware
async def cors_middleware(request, handler):
    origin = request.headers.get('Origin')
    if not is_browser_origin_allowed(origin):
        logger.info(f"Rejected request from origin={origin}")
        return web.Response(status=403, text='Forbidden origin')

    if request.method == "OPTIONS":
        response = web.Response(status=204)
    else:
        response = await handler(request)

    if response is None:
        return response

    return apply_cors_headers(response, origin)
