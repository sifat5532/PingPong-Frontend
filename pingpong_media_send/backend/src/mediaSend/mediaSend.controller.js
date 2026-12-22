import * as service from './mediaSend.service.js';

export async function sendMedia(req, res) {
  try{
    
    const media = await service.insertMedia({ files: req.files, conversation_id: req.validated.params.conversation_id, uploader_id: req.loggedInUser.user_id });
    res.status(201).json({ message: "Media uploaded successfully", mediaIds: req.files.map(f => f.filename) });
  } catch (error) {
    res.status(500).json({ error: "Failed to upload media" });
  }
}

export async function getMediaById(req, res) {
  try{
    await service.getMediaById({ res , user_id: req.loggedInUser.user_id , media_id: req.validated.params.media_id });
   
  } catch (error) {
    res.status(error.status || 500).json({ error: "Failed to get media" });
  }
}