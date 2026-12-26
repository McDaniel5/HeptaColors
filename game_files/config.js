const API_HOST = window.location.hostname;
const API_PORT = '3001';

export const API_BASE = `https://${API_HOST}:${API_PORT}`;
export const WS_URL = `wss://${API_HOST}:${API_PORT}/ws/competitive`;