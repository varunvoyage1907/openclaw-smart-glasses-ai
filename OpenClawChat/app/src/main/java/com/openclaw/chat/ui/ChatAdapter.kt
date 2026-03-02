package com.openclaw.chat.ui

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.RecyclerView
import com.openclaw.chat.R
import java.text.SimpleDateFormat
import java.util.*

class ChatAdapter(private val messages: List<ChatMessage>) : 
    RecyclerView.Adapter<ChatAdapter.MessageViewHolder>() {
    
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val layout = if (viewType == VIEW_TYPE_USER) {
            R.layout.item_message_user
        } else {
            R.layout.item_message_ai
        }
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return MessageViewHolder(view, viewType == VIEW_TYPE_USER)
    }
    
    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        val message = messages[position]
        holder.bind(message)
    }
    
    override fun getItemCount(): Int = messages.size
    
    override fun getItemViewType(position: Int): Int {
        return if (messages[position].isUser) VIEW_TYPE_USER else VIEW_TYPE_AI
    }
    
    inner class MessageViewHolder(itemView: View, private val isUserMessage: Boolean) : RecyclerView.ViewHolder(itemView) {
        private val tvMessage: TextView = itemView.findViewById(R.id.tvMessage)
        private val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        private val cardMessage: CardView = itemView.findViewById(R.id.cardMessage)
        private val cardImage: CardView? = itemView.findViewById(R.id.cardImage)
        private val ivMessageImage: ImageView? = itemView.findViewById(R.id.ivMessageImage)
        
        fun bind(message: ChatMessage) {
            tvMessage.text = message.text
            tvTime.text = timeFormat.format(Date(message.timestamp))
            
            // Show image if present (only for user messages)
            if (isUserMessage && message.imageData != null && cardImage != null && ivMessageImage != null) {
                val bitmap = BitmapFactory.decodeByteArray(message.imageData, 0, message.imageData.size)
                if (bitmap != null) {
                    ivMessageImage.setImageBitmap(bitmap)
                    cardImage.visibility = View.VISIBLE
                } else {
                    cardImage.visibility = View.GONE
                }
            } else {
                cardImage?.visibility = View.GONE
            }
            
            // Style based on state
            if (message.isError) {
                tvMessage.setTextColor(itemView.context.getColor(R.color.error_red))
            } else if (message.isTyping && !message.isUser) {
                tvMessage.setTextColor(itemView.context.getColor(R.color.typing_gray))
            } else {
                tvMessage.setTextColor(itemView.context.getColor(
                    if (message.isUser) R.color.white else R.color.ai_text
                ))
            }
        }
    }
    
    companion object {
        private const val VIEW_TYPE_USER = 1
        private const val VIEW_TYPE_AI = 2
    }
}
